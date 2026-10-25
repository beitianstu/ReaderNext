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
import org.json.JSONObject

/** Small offline shelf metadata and a durable cover; no account/session material. */
internal object LocalBookAssets {
    data class Info(val title: String, val author: String)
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
        val json = JSONObject(sidecar.readText())
        if (json.optInt("schema") != 1) return null
        Info(json.getString("title"), json.optString("author"))
    }.getOrNull()

    /** Called once after the final TXT commit, on IO; source progress is converted to TXT characters. */
    fun persist(context: Context, file: File, scope: String, book: BookInfo, source: ReaderPlugin,
                progress: ReadingProgress?, cover: Bitmap?) {
        val meta = JSONObject().put("schema", 1).put("title", book.title).put("author", book.author)
        write(metadata(file)) { it.write(meta.toString().toByteArray(Charsets.UTF_8)) }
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
