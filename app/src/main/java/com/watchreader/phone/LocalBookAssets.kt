package com.watchreader.phone

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.AtomicFile
import android.util.LruCache
import com.watchreader.Book
import com.watchreader.BookCache
import com.watchreader.fanqie.DownloadedNovel
import com.watchreader.fanqie.ReaderPlugin
import com.watchreader.fanqie.ReaderPlugin.BookInfo
import com.watchreader.fanqie.ReaderPlugin.ReadingProgress
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.security.SecureRandom

/** Small offline shelf metadata and a durable cover; no account/session material. */
internal object LocalBookAssets {
    data class Info(val title: String, val author: String, val bookId: String? = null)
    private val covers = object : LruCache<String, Bitmap>(6 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
    }
    private fun metadata(file: File) = File(file.parentFile, file.name + ".reader.json")
    fun coverFile(file: File) = File(file.parentFile, file.name + ".cover.jpg").takeIf { it.isFile && it.length() <= 2 * 1024 * 1024 }
    private fun coverKey(file: File) = file.absolutePath + ":" + file.lastModified() + ":" + file.length()
    fun cachedCover(file: File): Bitmap? = covers.get(coverKey(file))
    fun loadCover(file: File): Bitmap? {
        val key = coverKey(file)
        covers.get(key)?.let { return it }
        if (!file.isFile || file.length() > 2 * 1024 * 1024) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 360) sample *= 2
        val raw = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
        val scale = minOf(1f, 180f / maxOf(raw.width, raw.height))
        val image = if (scale < 1f) Bitmap.createScaledBitmap(raw, maxOf(1, (raw.width * scale).toInt()), maxOf(1, (raw.height * scale).toInt()), true).also { if (it !== raw) raw.recycle() } else raw
        image.prepareToDraw()
        covers.put(key, image)
        return image
    }
    fun info(file: File): Info? = runCatching {
        val sidecar = metadata(file)
        if (!sidecar.isFile || sidecar.length() > 16 * 1024) return null
        val text = sidecar.readText()
        if (jsonInt(text, "schema") != 1) return null
        val title = jsonString(text, "title") ?: return null
        val author = jsonString(text, "author").orEmpty()
        val bookId = jsonString(text, "bookId")?.takeIf(validId::matches)
        Info(title, author, bookId)
    }.getOrNull()

    private val validId = Regex("[A-Za-z0-9._:-]{1,64}")
    private val filenameId = Regex(""".+_([0-9]{6,24})\.txt""")
    private val fanqieBookId = Regex(""""book"\s*:\s*\{[^{}]*"id"\s*:\s*"?([0-9]{1,57})"?""")
    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }

    private fun jsonInt(json: String, key: String): Int? =
        Regex("\"${Regex.escape(key)}\"\\s*:\\s*(-?\\d+)").find(json)?.groupValues?.get(1)?.toIntOrNull()

    private fun jsonString(json: String, key: String): String? {
        val match = Regex("\"${Regex.escape(key)}\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])*)\"").find(json) ?: return null
        val raw = match.groupValues[1]
        return buildString(raw.length) {
            var i = 0
            while (i < raw.length) {
                val c = raw[i]
                if (c == '\\' && i + 1 < raw.length) {
                    when (val n = raw[i + 1]) {
                        '"', '\\', '/' -> { append(n); i += 2 }
                        'b' -> { append('\b'); i += 2 }
                        'f' -> { append('\u000C'); i += 2 }
                        'n' -> { append('\n'); i += 2 }
                        'r' -> { append('\r'); i += 2 }
                        't' -> { append('\t'); i += 2 }
                        'u' -> if (i + 5 < raw.length) {
                            append(raw.substring(i + 2, i + 6).toInt(16).toChar())
                            i += 6
                        } else { append(c); i++ }
                        else -> { append(n); i += 2 }
                    }
                } else { append(c); i++ }
            }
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

    @Synchronized
    fun resolveBookId(file: File, title: String, author: String): String {
        val existing = info(file)
        existing?.bookId?.let { return it }
        val source = File(file.parentFile, file.name + ".fanqie.json")
        if (source.isFile && source.length() <= 8 * 1024 * 1024) {
            val digits = runCatching { fanqieBookId.find(source.readText())?.groupValues?.get(1) }.getOrNull()
            if (digits != null) return "fanqie-$digits"
        }
        filenameId.matchEntire(file.name)?.let { return "fanqie-${it.groupValues[1]}" }
        val id = "local-" + hex(ByteArray(8).also { SecureRandom().nextBytes(it) })
        return try {
            writeMetadata(file, existing?.title ?: title, existing?.author ?: author, id)
            id
        } catch (_: java.io.IOException) {
            "local-" + hex(MessageDigest.getInstance("SHA-256").digest(title.toByteArray()).copyOf(8))
        }
    }

    @Synchronized
    fun registerCache(file: File, title: String, id: String) {
        val old = info(file)
        if (old?.bookId == "fanqie-$id" && old.title == title) return
        writeMetadata(file, title, old?.author.orEmpty(), "fanqie-$id")
    }

    @Synchronized
    private fun writeMetadata(file: File, title: String, author: String, id: String) {
        val json = "{\"schema\":1,\"title\":${jsonQuote(title)},\"author\":${jsonQuote(author)},\"bookId\":${jsonQuote(id)}}"
        val target = metadata(file).toPath().toAbsolutePath()
        val tmp = Files.createTempFile(target.parent, ".reader-", ".tmp")
        try {
            Files.write(tmp, json.toByteArray(Charsets.UTF_8))
            Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(tmp)
        }
    }

    /** Called once after the final TXT commit, on IO; source progress is converted to TXT characters. */
    fun persist(context: Context, file: File, scope: String, book: BookInfo, source: ReaderPlugin,
                progress: ReadingProgress?, cover: Bitmap?) {
        writeMetadata(file, book.title, book.author, "fanqie-${book.id}")
        if (cover != null) write(File(file.parentFile, file.name + ".cover.jpg")) {
            check(cover.compress(Bitmap.CompressFormat.JPEG, 90, it)) { "封面保存失败" }
        }
        if (progress == null || progress.bookId != book.id) return
        val prefs = context.getSharedPreferences(PhoneLibrary.PREFS, Context.MODE_PRIVATE)
        val key = "progress." + Book.cacheId(file)
        if (prefs.getLong("$key.timestamp", 0L) > progress.timestamp) return
        val opened = BookCache.open(file, PhoneLibrary.indexDir(context), null)
        val index = DownloadedNovel.load(file, scope, source).index(opened)
        val chapter = index.novel.chapters.indexOfFirst { it.id == progress.itemId }
        if (chapter < 0) return
        val offset = try {
            index.match(chapter, source.chapter(book.id, index.novel.chapters[chapter])).offset(progress)
        } catch (_: Exception) {
            // The TXT is already complete; retain chapter/page progress even if the network went away.
            index.bodyStarts[chapter] + (progress.pageRate.coerceIn(0.0, 1.0) * maxOf(0, index.ends[chapter] - index.bodyStarts[chapter] - 1)).toInt()
        }.coerceIn(0, maxOf(0, opened.charCount() - 1))
        val percent = offset * 100f / maxOf(1, opened.charCount())
        // Recheck after the potentially slow chapter request: never overwrite a newer local read.
        if (prefs.getLong("$key.timestamp", 0L) > progress.timestamp) return
        check(prefs.edit().putInt("$key.offset", offset).putLong("$key.timestamp", progress.timestamp)
            .putString(key, "$offset|0|$percent").commit()) { "本地阅读进度保存失败" }
    }

    private inline fun write(file: File, action: (java.io.FileOutputStream) -> Unit) {
        val atomic = AtomicFile(file)
        val output = atomic.startWrite()
        try { action(output); atomic.finishWrite(output) }
        catch (t: Throwable) { atomic.failWrite(output); throw t }
    }
}
