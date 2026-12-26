package com.watchreader.phone

import android.content.Context
import android.graphics.Bitmap
import android.util.LruCache
import android.os.SystemClock
import com.watchreader.fanqie.CoverArt
import com.watchreader.fanqie.LocalBookDownloader
import com.watchreader.fanqie.ProgressStore
import com.watchreader.fanqie.ProgressSync
import com.watchreader.fanqie.ReaderPlugin
import com.watchreader.fanqie.ReaderPlugin.BookDetails
import com.watchreader.fanqie.ReaderPlugin.BookInfo
import com.watchreader.fanqie.ReaderPlugin.ChapterContent
import com.watchreader.fanqie.ReaderPlugin.ChapterInfo
import com.watchreader.fanqie.ReaderPlugin.Comment
import com.watchreader.fanqie.ReaderPlugin.Page
import com.watchreader.fanqie.ReaderPlugin.Paragraph
import com.watchreader.fanqie.ReaderPlugin.ReadingProgress
import com.watchreader.fanqie.ReaderPlugin.ShelfGroup
import com.watchreader.fanqie.RemotePluginClient
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/**
 * 手机番茄 UI 的业务层：只经 [RemotePluginClient] 走既有 ContentProvider 接口，
 * 不读取 Cookie、不实现网络/签名/解密，也不复制分页与进度引擎。
 * 所有方法都在 IO 线程执行；调用方负责生命周期取消与 UI 状态。
 */
internal class FanqieSession(context: Context) : AutoCloseable {

    private val app = context.applicationContext
    val client = RemotePluginClient(app)

    /**
     * 插件页/详情页/书架预览可能在不同 IO 协程里同时读写这些缓存；
     * LinkedHashMap 不是线程安全的，所有访问都经过同一把锁。
     */
    private val cacheLock = Any()
    // Provider 元数据只有一个执行线程；在客户端排队，避免挤满其4个管道槽。
    private val metadataMutex = Mutex()
    private val progressMutexes = HashMap<String, Mutex>()
    private fun progressMutex(bookId: String) = synchronized(cacheLock) {
        progressMutexes.getOrPut(bookId) { Mutex() }
    }
    private val countCache = object : LinkedHashMap<String, Map<Int, Int>>(16, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Map<Int, Int>>?) = size > 24
    }
    private val checkedProgressAt = HashMap<String, Long>()
    private val directoryCache = object : LinkedHashMap<String, Pair<Long, List<ChapterInfo>>>(8, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<Long, List<ChapterInfo>>>?): Boolean = size > 8
    }
    private suspend fun <T> metadata(block: () -> T): T = io {
        metadataMutex.withLock { coroutineContext.ensureActive(); block() }
    }
    /** 换账号时自增：旧请求回来时不许写进新账号的缓存。 */
    @Volatile
    private var cacheGeneration = 0
    @Volatile
    private var sync: ProgressSync? = null
    private val detailsCache = object : LinkedHashMap<String, BookDetails>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, BookDetails>?): Boolean = size > 24
    }
    private val chapterCache = object : LinkedHashMap<String, ChapterContent>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ChapterContent>?): Boolean = size > 8
    }

    private val shelfPages = ShelfPages(client::bookshelf, SystemClock::elapsedRealtime)

    /** 仅缩略图，最多12MiB且不超过堆上限的1/16；不把详情大图放入书架缓存。 */
    private val thumbCache = object : LruCache<String, Bitmap>(
        minOf(12L * 1024 * 1024, Runtime.getRuntime().maxMemory() / 16).coerceAtLeast(1024 * 1024).toInt(),
    ) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    private val coverStore = FanqieCoverStore(app)
    private val coverUrlCache = object : LinkedHashMap<String, String>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean = size > 512
    }
    private val thumbMutexLock = Any()
    private class ThumbMutexEntry(val mutex: Mutex, var users: Int = 0)
    private val thumbMutexes = HashMap<String, ThumbMutexEntry>()

    /** 当前账号 scope 的 SHA-256；只用于隔离磁盘缩略图，不是账号 ID。 */
    @Volatile
    private var scopeKey = ""

    /** 缩略图最多同时下载 2 张，避免整屏网格一起打 CDN。 */
    private val thumbPermits = Semaphore(2)

    /** 分组预览最多同时读 2 组的第一页。 */
    private val previewPermits = Semaphore(2)

    @Volatile
    var loggedIn = false
        private set

    @Volatile
    var scope = "unconnected"
        private set

    @Volatile
    private var closed = false

    private suspend fun <T> io(block: suspend () -> T): T = withContext(Dispatchers.IO) { block() }

    /** 连接插件并把插件侧的旧进度并入当前账号的本地进度库（与手表 connectPlugin 一致）。 */
    suspend fun connect(): Boolean = metadata {
        client.refresh()
        val nextScope = client.accountScope()
        val nextLoggedIn = client.loggedIn()
        // 换账号/掉登录时先清掉详情、章节、分组预览和封面，避免跨账号残留；sync 同步复位。
        if (nextScope != scope || nextLoggedIn != loggedIn) clearCaches()
        scope = nextScope
        scopeKey = fanqieScopeKey(nextScope)
        loggedIn = nextLoggedIn
        sync = null
        if (nextLoggedIn) {
            val storage = ProgressStore(app, scope)
            for (legacy in client.legacyProgress()) {
                val local = storage.get(legacy.bookId)
                if (local == null || local.timestamp < legacy.timestamp) storage.put(legacy)
            }
            sync = ProgressSync(client, storage)
        }
        nextLoggedIn
    }

    suspend fun groups(): List<ShelfGroup> = metadata { client.shelfGroups() }

    suspend fun shelf(group: String, cursor: String): Page<BookInfo> =
        metadata { shelfPages.open(group, cursor) }

    suspend fun preview(group: String): List<BookInfo> = previewPermits.withPermit {
        metadata { shelfPages.preview(group) }
    }

    fun clearPreviews() = shelfPages.clear()

    suspend fun search(keyword: String, cursor: String): Page<BookInfo> =
        metadata { client.search(keyword, cursor) }

    suspend fun details(book: BookInfo): BookDetails = metadata {
        synchronized(cacheLock) { detailsCache[book.id] } ?: run {
            val generation = cacheGeneration
            val fresh = client.details(book)
            synchronized(cacheLock) {
                if (cacheGeneration == generation) {
                    detailsCache[book.id] = fresh
                    if (fresh.coverUrl.isNotEmpty()) coverUrlCache[book.id] = fresh.coverUrl
                }
            }
            fresh
        }
    }

    /** Pure memory lookup for the first visible frame; never decodes or touches disk. */
    fun cachedThumb(bookId: String): Bitmap? = thumbCache.get(bookId)

    /** 已解析的封面 URL；网格可把它写进快照，下次不再为了封面走详情 RPC。 */
    fun coverUrl(bookId: String): String? = synchronized(cacheLock) { coverUrlCache[bookId] }

    fun rememberCoverUrl(bookId: String, url: String) {
        if (bookId.isEmpty() || url.isEmpty()) return
        synchronized(cacheLock) { coverUrlCache[bookId] = url }
    }

    suspend fun directory(book: BookInfo, refresh: Boolean = false): List<ChapterInfo> = metadata {
        val now = System.currentTimeMillis()
        val generation = cacheGeneration
        synchronized(cacheLock) { directoryCache[book.id] }?.takeIf { !refresh && now - it.first < 300_000L }?.second
            ?: client.directory(book.id).also { fresh ->
                synchronized(cacheLock) {
                    if (cacheGeneration == generation) {
                        directoryCache[book.id] = now to fresh
                    }
                }
            }
    }

    suspend fun chapter(book: BookInfo, info: ChapterInfo): ChapterContent = io {
        val key = "${book.id}/${info.id}/${info.version}"
        synchronized(cacheLock) { chapterCache[key] } ?: run {
            val generation = cacheGeneration
            val content = client.chapter(book.id, info)
            if (content == null || content.bookId != book.id || content.itemId != info.id || content.paragraphs.isEmpty()) {
                throw IOException("本章内容暂不可读")
            }
            synchronized(cacheLock) {
                if (cacheGeneration == generation) chapterCache[key] = content
            }
            content
        }
    }

    /** 本机已保存的进度，只读 ProgressStore；不发起云端同步。 */
    suspend fun progressMap(bookIds: Collection<String>): Map<String, ReadingProgress> = io {
        val engine = sync ?: return@io emptyMap()
        val result = LinkedHashMap<String, ReadingProgress>()
        for (id in bookIds) {
            val progress = runCatching { engine.store.get(id) }.getOrNull()
            if (progress != null) result[id] = progress
        }
        result
    }

    fun progressKnownIds(): Set<String> = synchronized(cacheLock) { checkedProgressAt.keys.toSet() }

    /** 只刷新当前分组的过期进度：新版插件20本一批，旧插件逐本兼容；失败保持未知。 */
    suspend fun refreshProgress(bookIds: Collection<String>) = io {
        val engine = sync ?: return@io
        val generation = cacheGeneration
        val now = System.currentTimeMillis()
        val stale = synchronized(cacheLock) {
            bookIds.distinct().filter { now - (checkedProgressAt[it] ?: 0L) >= 120_000L }
        }
        val batchSize = if (client.supportsBatchProgress()) 20 else 1
        for (ids in stale.chunked(batchSize)) {
            coroutineContext.ensureActive()
            if (cacheGeneration != generation || sync !== engine) return@io
            try {
                metadata {
                    // Capture BEFORE network. Atomic replace protects a page turn while GET is in flight.
                    val before = ids.associateWith { engine.store.get(it) }
                    val remote = client.readProgressBatch(ids)
                    if (cacheGeneration == generation && sync === engine) {
                        for (id in ids) {
                            val local = before[id]
                            val cloud = remote[id]
                            if (cloud != null && (local == null || cloud.timestamp > local.timestamp)) {
                                engine.store.replace(local, cloud.clean())
                            }
                        }
                        synchronized(cacheLock) {
                            if (cacheGeneration == generation) ids.forEach { checkedProgressAt[it] = System.currentTimeMillis() }
                        }
                    }
                }
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                // A failed/unsupported batch must not turn existing or unknown progress into "unread".
                return@io
            }
        }
    }

    /** 拉取云端进度；云端不可用时退回本地，和手表 openBook 的降级一致。 */
    suspend fun progress(book: BookInfo): Pair<ReadingProgress?, String> = io {
        val engine = sync ?: return@io null to "尚未连接账号"
        try {
            val generation = cacheGeneration
            val pulled = metadata { engine.pull(book.id) }
            synchronized(cacheLock) { if (cacheGeneration == generation) checkedProgressAt[book.id] = System.currentTimeMillis() }
            pulled to when {
                pulled == null -> "暂无云端进度"
                pulled.dirty -> "有本地待同步进度"
                else -> "已读取云端进度"
            }
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            engine.store.get(book.id) to "云端暂不可用，使用本地进度"
        }
    }

    /** 在调用方调度 IO 前排队，保留同一本书的翻页顺序。 */
    suspend fun savePosition(
        chapter: ChapterContent,
        chapterIndex: Int,
        chapterCount: Int,
        offset: Int,
        timestamp: Long,
        accountScope: String,
    ): ReadingProgress? = progressMutex(chapter.bookId).withLock {
        io {
            val store = ProgressStore(app, accountScope)
            val saved = store.get(chapter.bookId)
            if (saved != null && saved.timestamp >= timestamp) return@io saved
            val progress = com.watchreader.fanqie.ChapterPosition.capture(
                chapter, chapterIndex, chapterCount, offset, timestamp,
            )
            if (progress.paragraph >= 0) store.replace(saved, progress)
            store.get(chapter.bookId)
        }
    }

    suspend fun flush(bookId: String, accountScope: String = scope): String = progressMutex(bookId).withLock {
        try {
            val result = metadata {
                val engine = sync?.takeIf { scope == accountScope } ?: return@metadata null
                val first = engine.flush(bookId)
                if (first == ProgressSync.Result.DEFERRED) engine.flush(bookId) else first
            }
            when (result) {
                null -> "尚未连接账号"
                ProgressSync.Result.SENT -> "已与番茄同步"
                ProgressSync.Result.REMOTE_NEWER -> "云端有较新进度，可立即同步到此处"
                ProgressSync.Result.DEFERRED -> "本地进度待上传"
                else -> "进度已是最新"
            }
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            "同步失败，本地进度待上传"
        }
    }

    suspend fun comments(chapter: ChapterContent, paragraph: Paragraph, cursor: String): Page<Comment> =
        metadata { client.comments(chapter, paragraph, cursor) }

    private fun countKey(chapter: ChapterContent) = "${chapter.bookId}:${chapter.itemId}:${chapter.version}"

    suspend fun commentCounts(chapter: ChapterContent): Map<Int, Int> {
        val key = countKey(chapter)
        val generation = cacheGeneration
        return try {
            metadata {
                synchronized(cacheLock) { countCache[key] } ?: run {
                    val counts = client.commentCounts(chapter).toMap()
                    synchronized(cacheLock) {
                        if (generation == cacheGeneration) countCache.getOrPut(key) { counts } else emptyMap()
                    }
                }
            }
        } catch (t: Exception) {
            if (t is CancellationException) throw t
            emptyMap()
        }
    }

    fun incrementCommentCount(chapter: ChapterContent, paragraphIndex: Int): Map<Int, Int> = synchronized(cacheLock) {
        val key = countKey(chapter)
        val counts = countCache[key].orEmpty()
        (counts + (paragraphIndex to (counts.getOrDefault(paragraphIndex, 0) + 1))).also { countCache[key] = it }
    }

    suspend fun publish(chapter: ChapterContent, paragraph: Paragraph, text: String): String =
        metadata { client.publish(chapter, paragraph, text) }

    suspend fun cover(book: BookInfo): Bitmap = io {
        val url = details(book).coverUrl
        if (url.isEmpty()) throw IOException("这本书暂无封面")
        CoverArt.load(url)
    }

    /**
     * 网格缩略图：只经详情缓存拿封面地址，再走既有 CoverArt（HTTPS/域名/大小限制不变）；
     * 按缩略图尺寸采样解码后缩到180px，最多2张并发（含磁盘解码）。
     * 失败返回 null，由 UI 显示诚实的书名占位。
     */
    suspend fun thumb(book: BookInfo, knownUrl: String? = null): Bitmap? = io {
        val key = book.id
        val generation = cacheGeneration
        val diskKey = scopeKey
        if (!knownUrl.isNullOrEmpty()) {
            synchronized(cacheLock) {
                if (cacheGeneration == generation) coverUrlCache[key] = knownUrl
            }
        }
        thumbCache.get(key)?.let { return@io it }
        thumbPermits.withPermit {
            withThumbLock(key) {
                thumbCache.get(key)?.let { return@withThumbLock it }
                if (diskKey.isNotEmpty()) {
                    coverStore.load(diskKey, key)?.let {
                        it.prepareToDraw()
                        synchronized(cacheLock) {
                            if (cacheGeneration == generation && scopeKey == diskKey) thumbCache.put(key, it)
                        }
                        return@withThumbLock it
                    }
                }
                val url = knownUrl?.takeIf { it.isNotEmpty() }
                    ?: coverUrl(key)
                    ?: runCatching { details(book).coverUrl }.getOrNull().orEmpty()
                if (url.isEmpty()) return@withThumbLock null
                synchronized(cacheLock) {
                    if (cacheGeneration == generation) coverUrlCache[key] = url
                }
                val loaded = runCatching { CoverArt.thumbnail(url, ThumbMaxPx) }.getOrNull() ?: return@withThumbLock null
                val scaled = scaleThumb(loaded)
                scaled.prepareToDraw()
                val belongsToCurrentScope = synchronized(cacheLock) {
                    if (cacheGeneration == generation && scopeKey == diskKey) {
                        thumbCache.put(key, scaled)
                        true
                    } else {
                        false
                    }
                }
                if (belongsToCurrentScope && diskKey.isNotEmpty()) coverStore.save(diskKey, key, scaled)
                scaled
            }
        }
    }

    private suspend fun <T> withThumbLock(bookId: String, block: suspend () -> T): T {
        val entry = synchronized(thumbMutexLock) {
            thumbMutexes.getOrPut(bookId) { ThumbMutexEntry(Mutex()) }.also { it.users++ }
        }
        try {
            return entry.mutex.withLock { block() }
        } finally {
            synchronized(thumbMutexLock) {
                entry.users--
                if (entry.users == 0 && thumbMutexes[bookId] === entry) thumbMutexes.remove(bookId)
            }
        }
    }

    private fun scaleThumb(source: Bitmap): Bitmap {
        val width = source.width
        val height = source.height
        val longest = maxOf(width, height)
        if (longest <= ThumbMaxPx || width <= 0 || height <= 0) return source
        val ratio = ThumbMaxPx.toFloat() / longest
        val targetWidth = (width * ratio).roundToInt().coerceAtLeast(1)
        val targetHeight = (height * ratio).roundToInt().coerceAtLeast(1)
        val scaled = Bitmap.createScaledBitmap(source, targetWidth, targetHeight, true)
        if (scaled !== source) source.recycle()
        return scaled
    }

    private fun clearCaches() {
        synchronized(cacheLock) {
            cacheGeneration++
            checkedProgressAt.clear()
            directoryCache.clear()
            detailsCache.clear()
            chapterCache.clear()
            countCache.clear()
            shelfPages.clear()
            coverUrlCache.clear()
        }
        thumbCache.evictAll()
        scopeKey = ""
        sync = null
    }

    /**
     * 下载到私有书库：复用 LocalBookDownloader 的分章断点/校验逻辑。
     * @return 完成的文件；null 表示用户暂停（已完成章节保留）
     */
    data class DownloadResult(val file: File, val directory: List<ChapterInfo>, val unchanged: Boolean)

    suspend fun download(
        book: BookInfo,
        chapters: List<ChapterInfo>,
        threads: Int,
        cancel: AtomicBoolean,
        onProgress: (Int, Int) -> Unit,
    ): DownloadResult? = io {
        val downloadScope = scope
        val generation = cacheGeneration
        val existing = downloadedFile(book)
        val current = if (existing != null) directory(book, refresh = true) else chapters
        val previousLength = existing?.length()
        val previousTime = existing?.lastModified()
        if (cancel.get() || closed || generation != cacheGeneration) return@io null
        val downloader = LocalBookDownloader(
            File(app.filesDir, "books"),
            File(app.filesDir, "fanqie-downloads"),
            threads.coerceIn(1, client.maxChapterThreads()),
        )
        val result = downloader.download(
            downloadScope,
            book,
            current,
            client,
            { cancel.get() || closed || generation != cacheGeneration },
            { done, total -> onProgress(done, total) },
            existing,
        ) ?: return@io null
        // An existing file already has its cover and local position. Never fetch its current chapter again.
        if (existing != null) {
            return@io DownloadResult(result, current, result.length() == previousLength && result.lastModified() == previousTime)
        }
        if (!cancel.get() && !closed) {
            if (scope != downloadScope || generation != cacheGeneration) {
                LocalBookAssets.persist(app, result, downloadScope, book, client, null, null)
                return@io DownloadResult(result, current, false)
            }
            val position = progress(book).first
            val image = try { thumb(book) } catch (t: Throwable) {
                if (t is CancellationException) throw t
                null
            }
            if (scope == downloadScope && generation == cacheGeneration) {
                LocalBookAssets.persist(app, result, downloadScope, book, client, position, image)
            }
        }
        DownloadResult(result, current, false)
    }

    /** Small, streaming source check only; never hash/open the novel or fetch the network on detail entry. */
    suspend fun downloadedFile(book: BookInfo): File? = io {
        val account = scope
        val files = File(app.filesDir, "books").listFiles { file ->
            file.name.endsWith("_${book.id}.txt") && file.isFile && file.length() > 0
        }.orEmpty()
        files.firstOrNull { file ->
            runCatching {
                val metadata = File(file.parentFile, file.name + ".fanqie.json")
                if (!metadata.isFile || metadata.length() > 8L * 1024 * 1024) return@runCatching false
                android.util.JsonReader(metadata.reader()).use { reader ->
                    reader.beginObject()
                    var matches = false
                    while (reader.hasNext()) {
                        if (reader.nextName() == "scope") {
                            matches = reader.nextString() == account
                            break
                        }
                        reader.skipValue()
                    }
                    matches
                }
            }.getOrDefault(false)
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        clearCaches()
        runCatching { client.close() }
    }

    companion object {
        /** 网格缩略图最长边。详情封面仍用 CoverArt 的大图。 */
        private const val ThumbMaxPx = 180

        /** 把插件/网络异常转成可读提示；保留既有业务错误原文。 */
        fun errorText(t: Throwable): String {
            if (t is java.net.SocketTimeoutException) return "网络超时，请检查连接后重试"
            if (t is java.net.UnknownHostException || t is javax.net.ssl.SSLException) {
                return "无法连接番茄服务器，请检查网络"
            }
            val message = t.message
            val prefixes = listOf(
                "番茄", "登录", "请先", "接口", "本章", "这本", "设备", "网络",
                "服务端", "段评", "封面", "下载", "请求过快",
            )
            if (message != null && prefixes.any { message.startsWith(it) }) return message
            return "操作未完成，请稍后重试"
        }
    }
}
