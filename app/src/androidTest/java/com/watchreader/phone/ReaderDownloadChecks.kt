package com.watchreader.phone

import android.app.Instrumentation
import android.graphics.Bitmap
import android.graphics.Color
import com.watchreader.Book
import com.watchreader.BookCache
import com.watchreader.fanqie.DownloadedNovel
import com.watchreader.fanqie.LocalBookDownloader
import com.watchreader.fanqie.ReaderPlugin
import com.watchreader.fanqie.ReaderPlugin.*
import com.watchreader.fanqie.RemotePluginClient
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** Disposable emulator only; synthetic chapters/positions, no real account or network. */
object ReaderDownloadChecks {
    @JvmStatic fun run(test: Instrumentation) {
        val ctx = test.targetContext
        val root = File(ctx.cacheDir, "reader-next-download-test").apply { mkdirs() }
        val book = BookInfo("991883390", "离线封面与进度测试", "合成作者")
        val mock = Source(70, 64)
        val books = File(root, "books")
        val work = File(root, "work")
        val cover = Bitmap.createBitmap(70, 100, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
        var progressKey: String? = null
        val prefs = ctx.getSharedPreferences(PhoneLibrary.PREFS, 0)
        try {
            val file = checkNotNull(LocalBookDownloader(books, work, 64).download("synthetic-scope", book, mock.list, mock, { false }, { _, _ -> }))
            check(mock.peak.get() == 64) { "64 real overlapping synthetic chapter workers" }
            val text = file.readText()
            check(mock.list.map { text.indexOf(it.title) }.zipWithNext().all { (a, b) -> a >= 0 && b > a }) { "Replies reordered into chapter order" }
            val p = ReadingProgress(book.id, mock.list[36].id, 36, 1, 8, -1, 123456, 0.52, 0.3, "v1", false)
            LocalBookAssets.persist(ctx, file, "synthetic-scope", book, mock, p, cover)
            val opened = BookCache.open(file, PhoneLibrary.indexDir(ctx), null)
            val index = DownloadedNovel.load(file, "synthetic-scope", mock).index(opened)
            val expected = index.match(36, mock.chapter(book.id, mock.list[36])).offset(p)
            val key = "progress." + Book.cacheId(file)
            progressKey = key
            check(prefs.getInt("$key.offset", -1) == expected && expected > 0) { "Online paragraph becomes exact local TXT offset" }
            check(prefs.getLong("$key.timestamp", 0L) == p.timestamp) { "Import retains source timestamp" }
            check(prefs.getString(key, "")!!.startsWith("$expected|")) { "Library and local reader share progress keys" }
            check(LocalBookAssets.info(file)?.title == book.title && LocalBookAssets.info(file)?.author == book.author)
            val restored = LocalBookAssets.loadCover(checkNotNull(LocalBookAssets.coverFile(file)))
            check(restored != null && restored.width * 100 == restored.height * 70) { "Persisted cover retains aspect ratio" }
            prefs.edit().putInt("$key.offset", expected + 1).putLong("$key.timestamp", p.timestamp + 1).commit()
            LocalBookAssets.persist(ctx, file, "synthetic-scope", book, mock, p, null)
            check(prefs.getInt("$key.offset", 0) == expected + 1) { "Older source progress cannot overwrite newer local progress" }

            val paused = Source(8, 3)
            val stop = AtomicBoolean()
            val pauseBooks = File(root, "pause-books")
            val pauseWork = File(root, "pause-work")
            check(LocalBookDownloader(pauseBooks, pauseWork, 3).download("synthetic-scope", book, paused.list, paused, stop::get,
                { done, _ -> if (done == 2) stop.set(true) }) == null)
            check(pauseBooks.listFiles().orEmpty().none { it.extension == "txt" })
            stop.set(false)
            check(LocalBookDownloader(pauseBooks, pauseWork, 3).download("synthetic-scope", book, paused.list, paused, stop::get, { _, _ -> }) != null)
            check(paused.peak.get() <= 3) { "Three-worker setting stays bounded on resume" }
            RemotePluginClient(ctx).use { client -> client.refresh(); check(client.maxChapterThreads() == 64) { "Installed phone provider advertises 64 slots" } }
        } finally {
            progressKey?.let { prefs.edit().remove(it).remove("$it.offset").remove("$it.timestamp").commit() }
            cover.recycle()
            root.deleteRecursively()
        }
    }

    private class Source(count: Int, private val overlap: Int) : ReaderPlugin {
        val list = List(count) { ChapterInfo("9918${it + 100}", "第${it + 1}章 合成章节", "v1") }
        private val started = CountDownLatch(overlap)
        private val active = AtomicInteger()
        val peak = AtomicInteger()
        override fun id() = "synthetic"
        override fun bookshelf(cursor: String?) = Page<BookInfo>(emptyList(), "", false)
        override fun search(keyword: String?, cursor: String?) = bookshelf(cursor)
        override fun directory(bookId: String?) = list
        override fun chapter(bookId: String, chapter: ChapterInfo): ChapterContent {
            val n = active.incrementAndGet()
            peak.accumulateAndGet(n, ::maxOf)
            started.countDown()
            try {
                check(started.await(20, TimeUnit.SECONDS)) { "Concurrent workers must really overlap" }
                Thread.sleep(if (chapter === list[0]) 40 else 2)
                return ChapterContent(bookId, chapter.id, chapter.title, "v1", List(3) { Paragraph(it, "这是第${it + 1}段合成正文，用来验证段落位置与离线导入，不能丢失正文内容。") })
            } finally { active.decrementAndGet() }
        }
        override fun comments(chapter: ChapterContent?, paragraph: Paragraph?, cursor: String?) = Page<Comment>(emptyList(), "", false)
        override fun publish(chapter: ChapterContent?, paragraph: Paragraph?, text: String?): String = error("No real posts")
    }
}
