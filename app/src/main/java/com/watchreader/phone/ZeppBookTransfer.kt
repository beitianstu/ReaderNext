package com.watchreader.phone

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.watchreader.TextDecoder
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
private const val PACKED_INDEX_MAGIC = 0x524e4304
private const val PACKED_INDEX_FOOTER_MAGIC = 0x524e4305
private const val MAX_CHAPTERS = (ZEPP_MAX_INDEX_BYTES - 20) / 4
private const val WINDOW_MS = 10 * 60 * 1000L

private val CHAPTER_HEADING = Regex(
    "^(?:第[ \\t\\u00a0\\u3000]*[0-9零〇一二三四五六七八九十百千万两]{1,12}[ \\t\\u00a0\\u3000]*[章节節回卷幕篇集话話]|chapter[ \\t\\u00a0\\u3000]*[0-9ivxlc]{1,6}(?![A-Za-z0-9_])|序章|序言|楔子|前言|引子|后记|後記|尾声|尾聲|番外|终章|終章)",
    RegexOption.IGNORE_CASE,
)

/** A one-book URL served from the phone, with requests restricted to this phone. */
internal class ZeppBookTransfer private constructor(
    private val listener: ServerSocket,
    private val title: String,
    private val bytes: ByteArray,
    private val id: String,
    private val bookId: String,
    private val hash: Long,
    private val indexBytes: ByteArray,
    private val indexHash: Long,
    private val key: String,
    private val onProgress: (Int) -> Unit,
    private val onFinished: (Boolean) -> Unit,
) : AutoCloseable {
    val address = "http://${listener.inetAddress.hostAddress}:${listener.localPort}/rn-zepp/$key"
    @Volatile private var closed = false
    private var expiresAt = System.nanoTime() + WINDOW_MS * 1_000_000L

    fun run() {
        var complete = false
        var served = 0
        var resumeBase = 0
        var indexServed = 0
        var lastProgress = 0
        try {
            listener.soTimeout = 1000
            while (!closed && !Thread.currentThread().isInterrupted && System.nanoTime() < expiresAt) {
                try {
                    listener.accept().use { socket ->
                        if (socket.inetAddress != listener.inetAddress) return@use
                        socket.soTimeout = 1500
                        val input = socket.getInputStream().buffered()
                        // HTTP without keep-alive. Consume the bounded header before replying.
                        val headers = StringBuilder()
                        val headerDeadline = System.nanoTime() + 2_000_000_000L
                        while (!closed && !Thread.currentThread().isInterrupted && System.nanoTime() < headerDeadline &&
                            headers.length < 4096 && !headers.endsWith("\r\n\r\n")) {
                            val b = input.read()
                            if (b < 0) break
                            headers.append(b.toChar())
                        }
                        val target = if (headers.endsWith("\r\n\r\n")) {
                            headers.toString().substringBefore("\r\n").split(' ').takeIf { it.size == 3 && it[0] == "GET" }?.get(1)
                        } else null
                        val prefix = "/rn-zepp/$key/"
                        val path = target?.takeIf { it.startsWith(prefix) }?.removePrefix(prefix)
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
                            ((offset - base) % chunkBytes == 0 || offset % chunkBytes == 0) && offset <= currentServed) minOf(chunkBytes, payload.size - offset) else 0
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
                                "{\"id\":\"$id\",\"bookId\":\"$bookId\",\"title\":${jsonQuote(title)},\"size\":${bytes.size},\"hash\":$hash,\"chunkSize\":$CHUNK_BYTES,\"batchSize\":$BATCH_BYTES,\"indexSize\":${indexBytes.size},\"indexHash\":$indexHash}"
                            count > 0 && offset != null && isBase64 -> "200 OK" to
                                "{\"offset\":$offset,\"b64\":\"${Base64.getEncoder().encodeToString(payload.copyOfRange(offset, offset + count))}\"}"
                            count > 0 && offset != null -> "200 OK" to
                                "{\"offset\":$offset,\"hex\":\"${hex(payload, offset, count)}\"}"
                            last -> "200 OK" to "{\"ok\":true}"
                            else -> "404 Not Found" to "{\"error\":\"传书地址或分块无效，请重新准备\"}"
                        }
                        val body = replyJson.toByteArray(Charsets.UTF_8)
                        val output = socket.getOutputStream().buffered()
                        output.write("HTTP/1.1 $status\r\nContent-Type: application/json; charset=utf-8\r\nContent-Length: ${body.size}\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n".toByteArray(Charsets.US_ASCII))
                        output.write(body)
                        output.flush()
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
                        if (last) complete = true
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

        fun prepare(
            book: PhoneBook,
            onProgress: (Int) -> Unit,
            onFinished: (Boolean) -> Unit,
            bindAddress: InetAddress = InetAddress.getByName("127.0.0.1"),
        ): ZeppBookTransfer {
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
            val token = ByteArray(16).also { SecureRandom().nextBytes(it) }
            val bookId = LocalBookAssets.resolveBookId(file, book.title.ifBlank { file.nameWithoutExtension }, book.author)
            val listener = ServerSocket(0, 4, bindAddress)
            return ZeppBookTransfer(listener, title, bytes, id, bookId, hash, indexBytes, indexHash,
                hex(token, 0, token.size), onProgress, onFinished)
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
