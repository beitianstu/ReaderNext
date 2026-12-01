package com.watchreader.phone

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.watchreader.TextDecoder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

internal const val ZEPP_MAX_BYTES = 4 * 1024 * 1024
internal const val ZEPP_MAX_INDEX_BYTES = 128 * 1024
private const val LEGACY_CHUNK_BYTES = 768
private const val CHUNK_BYTES = 1536
private const val BATCH_BYTES = 65536
private const val MAX_HEADING_BYTES = 256
private const val MAX_POST_BODY_BYTES = 64 * 1024
private const val PACKED_INDEX_MAGIC = 0x524e4304
private const val PACKED_INDEX_FOOTER_MAGIC = 0x524e4305
private const val MAX_CHAPTERS = (ZEPP_MAX_INDEX_BYTES - 20) / 4
private const val WINDOW_MS = 10 * 60 * 1000L

private val CHAPTER_HEADING = Regex(
    "^(?:第[ \\t\\u00a0\\u3000]*[0-9零〇一二三四五六七八九十百千万两]{1,12}[ \\t\\u00a0\\u3000]*[章节節回卷幕篇集话話]|chapter[ \\t\\u00a0\\u3000]*[0-9ivxlc]{1,6}(?![A-Za-z0-9_])|序章|序言|楔子|前言|引子|后记|後記|尾声|尾聲|番外|终章|終章)",
    RegexOption.IGNORE_CASE,
)

internal class PreparedZeppBook(
    val book: PhoneBook,
    val title: String,
    val bytes: ByteArray,
    val id: String,
    val bookId: String,
    val hash: Long,
    val indexBytes: ByteArray,
    val indexHash: Long,
    val chapterCount: Int,
) {
    fun toSentMeta(): ZeppSentMeta = ZeppSentMeta(
        bookId = bookId,
        size = bytes.size,
        hash = hash,
        chapterCount = chapterCount,
        sourceSize = book.file.length(),
        sourceModified = book.file.lastModified(),
        transferId = id,
    )
}

/**
 * Local HTTP transfer & watch-book-management server restricted strictly to this phone
 * (loopback 127.0.0.1 and this phone's own Wi-Fi IPv4).
 */
internal class ZeppBookTransfer private constructor(
    private val listener: ServerSocket,
    private val key: String,
    private val allowedHost: InetAddress?,
    private val allowLoopback: Boolean,
    private val singleShot: Boolean,
    initialBook: PreparedZeppBook?,
    private val onWatchBooksSync: ((List<ZeppWatchBook>) -> List<String>)?,
    private val onProgress: (Int) -> Unit,
    private val onFinished: (Boolean) -> Unit,
    private val onBookTransferred: ((PreparedZeppBook) -> Unit)?,
    val preferredPortUsed: Boolean = true,
) : AutoCloseable {
    val localPort: Int = listener.localPort
    val address: String = if (listener.inetAddress.isAnyLocalAddress) {
        "http://127.0.0.1:$localPort/rn-zepp/$key"
    } else {
        "http://${listener.inetAddress.hostAddress}:$localPort/rn-zepp/$key"
    }
    val loopbackUrl: String = "http://127.0.0.1:$localPort/rn-zepp/$key"
    val wifiUrl: String? = (allowedHost as? Inet4Address)?.hostAddress?.let { "http://$it:$localPort/rn-zepp/$key" }

    @Volatile private var closed = false
    @Volatile private var activeBook: PreparedZeppBook? = initialBook
    @Volatile private var bookVersion: Int = 1
    private var expiresAt = System.nanoTime() + WINDOW_MS * 1_000_000L

    fun setBook(prepared: PreparedZeppBook) {
        activeBook = prepared
        bookVersion++
        expiresAt = System.nanoTime() + WINDOW_MS * 1_000_000L
    }

    fun clearBook() {
        activeBook = null
        bookVersion++
    }

    private fun isAllowedClient(client: InetAddress): Boolean {
        if (!listener.inetAddress.isAnyLocalAddress) return client == listener.inetAddress
        if (allowLoopback && client.isLoopbackAddress) return true
        if (allowedHost != null && client == allowedHost) return true
        return false
    }

    fun run() {
        var complete = false
        var trackedVersion = -1
        var served = 0
        var resumeBase = 0
        var indexServed = 0
        var lastProgress = 0
        try {
            listener.soTimeout = 1000
            while (!closed && !Thread.currentThread().isInterrupted && (!singleShot || System.nanoTime() < expiresAt)) {
                try {
                    listener.accept().use { socket ->
                        if (!isAllowedClient(socket.inetAddress)) return@use
                        socket.soTimeout = 2000
                        val input = socket.getInputStream().buffered()
                        val headers = StringBuilder()
                        val headerDeadline = System.nanoTime() + 2_000_000_000L
                        while (!closed && !Thread.currentThread().isInterrupted && System.nanoTime() < headerDeadline &&
                            headers.length < 4096 && !headers.endsWith("\r\n\r\n")) {
                            val b = input.read()
                            if (b < 0) break
                            headers.append(b.toChar())
                        }
                        if (!headers.endsWith("\r\n\r\n")) return@use

                        val headerText = headers.toString()
                        val reqParts = headerText.substringBefore("\r\n").split(' ')
                        val method = reqParts.getOrNull(0)
                        val target = reqParts.takeIf { it.size == 3 }?.get(1)
                        val prefix = "/rn-zepp/$key/"
                        val path = target?.takeIf { it.startsWith(prefix) }?.removePrefix(prefix)

                        val currentVersion = bookVersion
                        if (currentVersion != trackedVersion) {
                            trackedVersion = currentVersion
                            served = 0
                            resumeBase = 0
                            indexServed = 0
                            lastProgress = 0
                        }
                        val current = activeBook

                        if (method == "POST" && path == "watch-books") {
                            val contentLength = parseContentLength(headerText)
                            val bodyBytes = readFixedBody(input, contentLength)
                            val reply = handleWatchBooks(bodyBytes, current != null)
                            writeJsonResponse(socket, "200 OK", reply)
                            expiresAt = System.nanoTime() + WINDOW_MS * 1_000_000L
                            return@use
                        }

                        if (method != "GET") {
                            writeJsonResponse(socket, "405 Method Not Allowed", "{\"error\":\"不支持的请求方法\"}")
                            return@use
                        }

                        if (current == null) {
                            val (st, json) = if (path == "meta") {
                                "200 OK" to "{\"idle\":true}"
                            } else {
                                "404 Not Found" to "{\"error\":\"当前未选择待传书籍\"}"
                            }
                            writeJsonResponse(socket, st, json)
                            return@use
                        }

                        val id = current.id
                        val bytes = current.bytes
                        val indexBytes = current.indexBytes
                        var isIndex = false
                        var isBase64 = false
                        var chunkBytes = CHUNK_BYTES
                        val offset = when {
                            path?.startsWith("chunk/$id/") == true -> {
                                chunkBytes = LEGACY_CHUNK_BYTES
                                path.removePrefix("chunk/$id/").toIntOrNull()
                            }
                            path?.startsWith("chunk2/$id/") == true -> path.removePrefix("chunk2/$id/").toIntOrNull()
                            path?.startsWith("batch/$id/") == true -> {
                                isBase64 = true
                                chunkBytes = BATCH_BYTES
                                path.removePrefix("batch/$id/").toIntOrNull()
                            }
                            path?.startsWith("index/$id/") == true -> {
                                isIndex = true
                                chunkBytes = LEGACY_CHUNK_BYTES
                                path.removePrefix("index/$id/").toIntOrNull()
                            }
                            path?.startsWith("index2/$id/") == true -> {
                                isIndex = true
                                path.removePrefix("index2/$id/").toIntOrNull()
                            }
                            path?.startsWith("indexbatch/$id/") == true -> {
                                isIndex = true
                                isBase64 = true
                                chunkBytes = BATCH_BYTES
                                path.removePrefix("indexbatch/$id/").toIntOrNull()
                            }
                            else -> null
                        }
                        val payload = if (isIndex) indexBytes else bytes
                        val currentServed = if (isIndex) indexServed else served
                        val last = (path == "done/$id" && served == bytes.size) || path == "already/$id"
                        val base = if (isIndex) 0 else resumeBase
                        val count = if (offset != null && offset >= base && offset < payload.size &&
                            ((offset - base) % chunkBytes == 0 || offset % chunkBytes == 0) && offset <= currentServed) {
                            minOf(chunkBytes, payload.size - offset)
                        } else 0
                        val (status, replyJson) = when {
                            path?.startsWith("prefix/$id/") == true -> {
                                val parts = path.removePrefix("prefix/$id/").split('/')
                                val length = parts.first().toIntOrNull()
                                val expected = parts.getOrNull(1)?.takeIf { it.matches(Regex("[0-9]+")) }?.toUIntOrNull()
                                if (parts.size == 2 && length != null && length in 1 until bytes.size &&
                                    expected?.toLong() == fnv1a(bytes, 0, length)) {
                                    resumeBase = length
                                    served = maxOf(served, length)
                                    "200 OK" to "{\"match\":true,\"offset\":$length}"
                                } else "200 OK" to "{\"match\":false}"
                            }
                            path == "meta" -> "200 OK" to
                                "{\"id\":\"$id\",\"bookId\":\"${current.bookId}\",\"title\":${jsonQuote(current.title)},\"size\":${bytes.size},\"hash\":${current.hash},\"chunkSize\":$CHUNK_BYTES,\"batchSize\":$BATCH_BYTES,\"indexSize\":${indexBytes.size},\"indexHash\":${current.indexHash}}"
                            count > 0 && offset != null && isBase64 -> "200 OK" to
                                "{\"offset\":$offset,\"b64\":\"${Base64.getEncoder().encodeToString(payload.copyOfRange(offset, offset + count))}\"}"
                            count > 0 && offset != null -> "200 OK" to
                                "{\"offset\":$offset,\"hex\":\"${hex(payload, offset, count)}\"}"
                            last -> "200 OK" to "{\"ok\":true}"
                            else -> "404 Not Found" to "{\"error\":\"传书地址或分块无效，请重新准备\"}"
                        }
                        writeJsonResponse(socket, status, replyJson)
                        if (path == "meta" || count > 0) expiresAt = System.nanoTime() + WINDOW_MS * 1_000_000L
                        if (path == "meta" && served == 0) onProgress(0)
                        if (count > 0 && offset != null) {
                            if (isIndex) {
                                indexServed = maxOf(indexServed, offset + count)
                            } else if (offset + count > served) {
                                served = offset + count
                                val progress = served * 100 / bytes.size
                                if (progress != lastProgress) {
                                    lastProgress = progress
                                    onProgress(progress)
                                }
                            }
                        }
                        if (last) {
                            if (singleShot) {
                                complete = true
                            } else {
                                onBookTransferred?.invoke(current)
                                activeBook = null
                                bookVersion++
                            }
                        }
                    }
                } catch (_: SocketTimeoutException) {
                    // Keep listening until the window expires or the user stops it.
                } catch (_: IOException) {
                    if (listener.isClosed) break
                }
                if (complete) break
            }
        } finally {
            val stopped = closed
            close()
            if (!stopped && !Thread.currentThread().isInterrupted) onFinished(complete)
        }
    }

    private fun handleWatchBooks(bodyBytes: ByteArray, hasBook: Boolean): String {
        val watchBooks = runCatching {
            val root = ZeppJson.objectOf(String(bodyBytes, Charsets.UTF_8))
            val list = root["books"] as? List<*> ?: emptyList<Any?>()
            list.mapNotNull { entry ->
                val map = entry as? Map<*, *> ?: return@mapNotNull null
                val bookId = (map["bookId"] as? String).orEmpty().ifBlank {
                    (map["transferId"] as? String).orEmpty()
                }
                val title = (map["title"] as? String).orEmpty()
                if (bookId.isBlank() || title.isBlank()) return@mapNotNull null
                ZeppWatchBook(
                    bookId = bookId,
                    title = title,
                    size = (map["size"] as? Long) ?: 0L,
                    transferId = (map["transferId"] as? String).orEmpty(),
                )
            }
        }.getOrElse { emptyList() }
        val deletes = onWatchBooksSync?.invoke(watchBooks).orEmpty()
        return ZeppJson.encode(
            mapOf(
                "ok" to true,
                "deleteBookIds" to deletes,
                "hasBook" to hasBook,
            )
        )
    }

    private fun parseContentLength(headers: String): Int {
        for (line in headers.split("\r\n")) {
            if (line.startsWith("Content-Length:", ignoreCase = true)) {
                return line.substringAfter(':').trim().toIntOrNull()?.coerceIn(0, MAX_POST_BODY_BYTES) ?: 0
            }
        }
        return 0
    }

    private fun readFixedBody(input: java.io.InputStream, length: Int): ByteArray {
        if (length <= 0) return ByteArray(0)
        val out = ByteArrayOutputStream(length)
        val buf = ByteArray(minOf(4096, length))
        var remaining = length
        while (remaining > 0) {
            val read = input.read(buf, 0, minOf(buf.size, remaining))
            if (read <= 0) break
            out.write(buf, 0, read)
            remaining -= read
        }
        return out.toByteArray()
    }

    private fun writeJsonResponse(socket: java.net.Socket, status: String, replyJson: String) {
        val body = replyJson.toByteArray(Charsets.UTF_8)
        val output = socket.getOutputStream().buffered()
        output.write(
            ("HTTP/1.1 $status\r\nContent-Type: application/json; charset=utf-8\r\nContent-Length: ${body.size}\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n")
                .toByteArray(Charsets.US_ASCII)
        )
        output.write(body)
        output.flush()
    }

    override fun close() {
        closed = true
        runCatching { listener.close() }
    }

    companion object {
        @Suppress("DEPRECATION") // Also find Wi-Fi when a VPN is the active network.
        fun wifiAddress(context: Context): Inet4Address? {
            val manager = context.getSystemService(ConnectivityManager::class.java) ?: return null
            for (network in manager.allNetworks) {
                if (manager.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) != true) continue
                val addresses = manager.getLinkProperties(network)?.linkAddresses.orEmpty()
                for (link in addresses) {
                    val address = link.address
                    if (address is Inet4Address && address.isSiteLocalAddress) return address
                }
            }
            return null
        }

        internal fun fnv1a(bytes: ByteArray, start: Int = 0, length: Int = bytes.size - start): Long {
            var hash = 0x811c9dc5.toInt()
            for (i in start until start + length) hash = (hash xor (bytes[i].toInt() and 255)) * 0x01000193
            return hash.toLong() and 0xffffffffL
        }

        internal fun buildChapterIndex(bytes: ByteArray, hash: Long): Pair<ByteArray, Long> {
            val records = ArrayList<Int>()
            fun add(start: Int, body: Int) {
                if (records.size < MAX_CHAPTERS) records.add((start shl 9) or (body - start))
            }
            var start = 0
            while (start < bytes.size) {
                var end = start
                while (end < bytes.size && bytes[end] != 10.toByte()) end++
                val length = end - start
                val body = if (end < bytes.size) end + 1 else bytes.size
                if (length in 1..MAX_HEADING_BYTES) {
                    val lineTitle = String(bytes, start, length, Charsets.UTF_8).trim { it.isWhitespace() }
                    if (lineTitle.length <= 64 && CHAPTER_HEADING.containsMatchIn(lineTitle)) {
                        if (records.isEmpty() && start > 0) add(0, 0)
                        add(start, body)
                    }
                }
                start = end + 1
            }
            if (records.isEmpty()) add(0, 0)
            val buffer = ByteBuffer.allocate(16 + records.size * 4 + 4).order(ByteOrder.LITTLE_ENDIAN)
            buffer.putInt(PACKED_INDEX_MAGIC)
            buffer.putInt(hash.toInt())
            buffer.putInt(bytes.size)
            buffer.putInt(records.size)
            for (record in records) buffer.putInt(record)
            buffer.putInt(PACKED_INDEX_FOOTER_MAGIC)
            val indexBytes = buffer.array()
            return indexBytes to fnv1a(indexBytes)
        }

        internal fun encodeBook(book: PhoneBook): PreparedZeppBook {
            val file: File = book.file
            if (!file.isFile || !file.canRead()) throw IOException("无法读取这本书的 TXT 文件")
            if (file.length() == 0L) throw IOException("TXT 没有正文")
            if (file.length() > ZEPP_MAX_BYTES * 2L + 2) throw IOException("这本书超过手表的 4 MiB 上限")
            val bytes = TextDecoder.decode(file).text.replace("\r\n", "\n").replace('\r', '\n').trim().toByteArray(Charsets.UTF_8)
            if (bytes.isEmpty()) throw IOException("TXT 没有正文")
            if (bytes.size > ZEPP_MAX_BYTES) throw IOException("转为 UTF-8 后超过手表的 4 MiB 上限")
            val title = book.title.trim().ifEmpty { file.nameWithoutExtension }.take(80)
            val digest = MessageDigest.getInstance("SHA-256")
            digest.update(title.toByteArray(Charsets.UTF_8))
            digest.update(0.toByte())
            val id = hex(digest.digest(bytes), 0, 16)
            val hash = fnv1a(bytes)
            val (indexBytes, indexHash) = buildChapterIndex(bytes, hash)
            val chapterCount = ByteBuffer.wrap(indexBytes).order(ByteOrder.LITTLE_ENDIAN).getInt(12)
            val bookId = LocalBookAssets.resolveBookId(file, book.title.ifBlank { file.nameWithoutExtension }, book.author)
            return PreparedZeppBook(book, title, bytes, id, bookId, hash, indexBytes, indexHash, chapterCount)
        }

        fun prepare(
            book: PhoneBook,
            onProgress: (Int) -> Unit,
            onFinished: (Boolean) -> Unit,
            bindAddress: InetAddress = InetAddress.getByName("127.0.0.1"),
        ): ZeppBookTransfer {
            val prepared = encodeBook(book)
            val token = ByteArray(16).also { SecureRandom().nextBytes(it) }
            val listener = ServerSocket(0, 4, bindAddress)
            return ZeppBookTransfer(
                listener = listener,
                key = hex(token, 0, token.size),
                allowedHost = bindAddress,
                allowLoopback = bindAddress.isLoopbackAddress,
                singleShot = true,
                initialBook = prepared,
                onWatchBooksSync = null,
                onProgress = onProgress,
                onFinished = onFinished,
                onBookTransferred = null,
            )
        }

        fun startSession(
            pair: ZeppPair,
            wifiHost: Inet4Address?,
            onWatchBooksSync: (List<ZeppWatchBook>) -> List<String>,
            onProgress: (Int) -> Unit,
            onBookTransferred: (PreparedZeppBook) -> Unit,
        ): ZeppBookTransfer {
            val anyAddr = InetAddress.getByName("0.0.0.0")
            var preferredUsed = true
            val listener = try {
                ServerSocket(pair.port, 8, anyAddr)
            } catch (_: IOException) {
                preferredUsed = false
                ServerSocket(0, 8, anyAddr)
            }
            return ZeppBookTransfer(
                listener = listener,
                key = pair.key,
                allowedHost = wifiHost,
                allowLoopback = true,
                singleShot = false,
                initialBook = null,
                onWatchBooksSync = onWatchBooksSync,
                onProgress = onProgress,
                onFinished = {},
                onBookTransferred = onBookTransferred,
                preferredPortUsed = preferredUsed,
            )
        }

        private fun hex(bytes: ByteArray, start: Int, count: Int): String = buildString(count * 2) {
            val digits = "0123456789abcdef"
            for (i in start until start + count) {
                val value = bytes[i].toInt() and 255
                append(digits[value ushr 4]); append(digits[value and 15])
            }
        }

        private fun jsonQuote(value: String): String = buildString(value.length + 2) {
            append('"')
            for (ch in value) {
                when (ch) {
                    '\\' -> append("\\\\")
                    '"' -> append("\\\"")
                    '\b' -> append("\\b")
                    '\u000C' -> append("\\f")
                    '\n' -> append("\\n")
                    '\r' -> append("\\r")
                    '\t' -> append("\\t")
                    else -> if (ch < ' ') append(String.format("\\u%04x", ch.code)) else append(ch)
                }
            }
            append('"')
        }
    }
}
