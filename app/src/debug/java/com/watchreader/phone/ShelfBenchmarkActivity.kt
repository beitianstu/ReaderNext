package com.watchreader.phone

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.view.FrameMetrics
import android.view.Window
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.watchreader.fanqie.ReaderPlugin.BookInfo
import com.watchreader.fanqie.ReaderPlugin.ShelfGroup
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import ui.feice.mochi.effect.overscroll.ProvideMochiOverscroll
import ui.feice.mochi.basic.Text
import ui.feice.mochi.theme.MochiTheme
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.max

/** Debug-only deterministic workload for the real shelf grid and card composables. */
class ShelfBenchmarkActivity : ComponentActivity() {
    private data class Sample(
        val atNs: Long,
        val phase: String,
        val action: String,
        val droppedReports: Int,
        val values: Map<String, Long>,
    )
    private val sampleLock = Any()
    private val samples = ArrayList<Sample>()
    private var droppedReportTotal = 0L
    private lateinit var metricsThread: HandlerThread
    private lateinit var metricsHandler: Handler
    @Volatile private var phase = "setup"
    @Volatile private var action = "preload"
    private lateinit var session: FanqieSession
    private lateinit var books: List<BookInfo>
    private lateinit var groups: List<ShelfGroup>
    private val scopeKey = fanqieScopeKey("watchreader-debug-shelf-benchmark-v1")
    private val frameListener = Window.OnFrameMetricsAvailableListener { _, metrics, droppedReports ->
        val values = linkedMapOf(
            "total" to metrics.getMetric(FrameMetrics.TOTAL_DURATION).toLong(),
            "draw" to metrics.getMetric(FrameMetrics.DRAW_DURATION).toLong(),
            "layout" to metrics.getMetric(FrameMetrics.LAYOUT_MEASURE_DURATION).toLong(),
            "sync" to metrics.getMetric(FrameMetrics.SYNC_DURATION).toLong(),
            "command_issue" to metrics.getMetric(FrameMetrics.COMMAND_ISSUE_DURATION).toLong(),
            "swap" to metrics.getMetric(FrameMetrics.SWAP_BUFFERS_DURATION).toLong(),
        )
        if (Build.VERSION.SDK_INT >= 31) values["gpu"] = metrics.getMetric(FrameMetrics.GPU_DURATION).toLong()
        values["first_draw_frame"] = metrics.getMetric(FrameMetrics.FIRST_DRAW_FRAME).toLong()
        synchronized(sampleLock) {
            droppedReportTotal += droppedReports
            samples.add(Sample(System.nanoTime(), phase, action, droppedReports, values))
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val label = intent.getStringExtra("label").orEmpty().replace(Regex("[^A-Za-z0-9._-]"), "_").take(48).ifBlank { "run" }
        val mode = intent.getStringExtra("mode").orEmpty().take(64)
        books = List(120) { i -> BookInfo("bench-${i + 1}", "合成书籍 ${i + 1}", "性能样本") }
        groups = List(12) { i -> ShelfGroup("group-${i + 1}", "分组 ${i + 1}", 10) }
        session = FanqieSession(this)
        // Scope is a valid fixed SHA-256, injected only into this debug fixture.
        FanqieSession::class.java.getDeclaredField("scopeKey").apply { isAccessible = true }.set(session, scopeKey)
        metricsThread = HandlerThread("ShelfBenchmarkMetrics").apply { start() }
        metricsHandler = Handler(metricsThread.looper)
        setContent { BenchmarkContent(label, mode) }
    }

    private fun seedCoverDiskCache() {
        val store = FanqieCoverStore(this)
        books.forEachIndexed { i, book ->
            val bitmap = Bitmap.createBitmap(126, 180, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            paint.color = android.graphics.Color.rgb((48 + i * 37) % 210, (72 + i * 53) % 210, (90 + i * 29) % 210)
            canvas.drawColor(paint.color)
            paint.color = android.graphics.Color.WHITE
            paint.textSize = 19f
            canvas.drawText("WATCH READER", 10f, 35f, paint)
            paint.textSize = 27f
            canvas.drawText("BOOK ${i + 1}", 12f, 150f, paint)
            store.save(scopeKey, book.id, bitmap)
            bitmap.recycle()
        }
    }

    @androidx.compose.runtime.Composable
    private fun BenchmarkContent(label: String, mode: String) {
        val gridState = rememberLazyGridState()
        var page by remember { mutableIntStateOf(0) }
        var started by remember { mutableStateOf(false) }

        ReadingAppTheme {
            ProvideMochiOverscroll {
                Column(Modifier.fillMaxSize().background(MochiTheme.colorScheme.background)) {
                Row(Modifier.fillMaxWidth().padding(8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    listOf("主页书架", "番茄书架", "分组").forEachIndexed { index, title ->
                        Text(title, Modifier.clickable { page = index }.padding(8.dp), color = MochiTheme.colorScheme.onSurface)
                    }
                }
                val state = gridState
                Box(Modifier.weight(1f)) {
                    ShelfGridScreen(
                        title = when (page) { 0 -> "主页书架"; 1 -> "番茄书架"; else -> "分组书架" },
                        subtitle = "120 本合成封面 · $mode",
                        reserveBottomBar = false,
                        state = state,
                    ) {
                        if (page == 2) {
                            items(groups.size, key = { groups[it].id }) { index ->
                                val group = groups[index]
                                ShelfGroupCard(
                                    group = group, session = session, preview = books.drop(index * 4).take(4), coverUrlFor = { null },
                                    revision = 0, onClick = {}, onVisible = {},
                                )
                            }
                        } else {
                            items(books.size, key = { books[it].id }) { index ->
                                val book = books[index]
                                ShelfBookCard(title = book.title, info = "性能样本 · ${index + 1}", onClick = {}, cover = {
                                    Box(Modifier.fillMaxWidth().aspectRatio(ShelfRules.CoverAspect)) {
                                        FanqieCoverImage(
                                            session = session, book = book, revision = 0,
                                            modifier = Modifier.fillMaxSize(), shape = RoundedCornerShape(12.dp),
                                        )
                                    }
                                })
                            }
                        }
                    }
                }
            }
        }
        }

        LaunchedEffect(Unit) {
            if (started) return@LaunchedEffect
            started = true
            withContext(Dispatchers.IO) {
                seedCoverDiskCache()
                books.forEach { session.thumb(it) }
            }
            // Exercise every row once BEFORE measurement: first display/composition is allowed to load.
            phase = "first_display_warmup"
            for (index in 0 until books.size step 6) {
                gridState.scrollToItem(index)
                delay(100)
            }
            gridState.scrollToItem(0)
            page = 2
            delay(700)
            page = 0
            delay(1500)
            window.addOnFrameMetricsAvailableListener(frameListener, metricsHandler)
            phase = "warm_scroll_30s"
            val end = System.nanoTime() + 30_000_000_000L
            var nextIndex = 6
            var step = 6
            while (System.nanoTime() < end) {
                action = if (step > 0) "scroll_down" else "scroll_up"
                gridState.animateScrollToItem(nextIndex.coerceIn(0, books.lastIndex))
                nextIndex += step
                if (nextIndex >= books.lastIndex) { nextIndex = books.lastIndex; step = -6 }
                else if (nextIndex <= 0) { nextIndex = 0; step = 6 }
            }
            phase = "page_and_group_switches"
            repeat(8) { n ->
                action = "switch_shelf_${n + 1}"; page = if (n % 2 == 0) 1 else 0
                gridState.scrollToItem(0); delay(550)
                action = "switch_group_${n + 1}"; page = 2
                gridState.scrollToItem(0); delay(550)
            }
            phase = "complete"
            window.removeOnFrameMetricsAvailableListener(frameListener)
            val barrier = CountDownLatch(1)
            metricsHandler.post { barrier.countDown() }
            val (snapshot, droppedTotal) = withContext(Dispatchers.IO) {
                barrier.await(2, TimeUnit.SECONDS)
                synchronized(sampleLock) { samples.toList() to droppedReportTotal }
            }
            val output = withContext(Dispatchers.IO) { writeResults(label, mode, snapshot, droppedTotal) }
            Log.i("SHELF_BENCHMARK_DONE", "file=${output.absolutePath} samples=${samples.size} label=$label mode=$mode")
        }
    }

    private fun writeResults(label: String, mode: String, samples: List<Sample>, droppedTotal: Long): File {
        val valid = samples.filter { (it.values["total"] ?: -1L) >= 0L }
        val slow = valid.filter { (it.values["total"] ?: 0L) > 50_000_000L }
        val clusters = JSONArray()
        var clusterStart = -1
        var clusterCount = 0
        var clusterMax = 0L
        fun finishCluster(end: Int) {
            if (clusterCount > 0) clusters.put(JSONObject().put("start_sample", clusterStart).put("end_sample", end).put("count", clusterCount).put("max_ms", clusterMax / 1_000_000.0))
            clusterStart = -1; clusterCount = 0; clusterMax = 0
        }
        valid.forEachIndexed { index, sample ->
            val total = sample.values["total"] ?: 0L
            if (total > 50_000_000L) {
                if (clusterStart < 0) clusterStart = index
                clusterCount++; clusterMax = max(clusterMax, total)
            } else finishCluster(index - 1)
        }
        finishCluster(valid.lastIndex)
        val rows = JSONArray()
        samples.forEach { sample ->
            val row = JSONObject().put("at_ns", sample.atNs).put("phase", sample.phase)
                .put("action", sample.action).put("dropped_reports_since_previous", sample.droppedReports)
            sample.values.forEach { (key, value) -> row.put("${key}_ns", value) }
            rows.put(row)
        }
        val json = JSONObject()
            .put("label", label).put("mode", mode).put("warm_phase", "warm_scroll_30s")
            .put("book_count", 120).put("cover_px", "126x180")
            .put("sample_count", samples.size).put("valid_total_duration_sample_count", valid.size)
            .put("dropped_report_count", droppedTotal).put("over_50ms_count", slow.size)
            .put("over_50ms_clusters", clusters).put("samples", rows)
        val cache = FanqieSession::class.java.getDeclaredField("thumbCache").apply { isAccessible = true }.get(session) as android.util.LruCache<*, *>
        json.put("cache_bytes", cache.size()).put("cache_max_bytes", cache.maxSize())
            .put("cache_hits", cache.hitCount()).put("cache_misses", cache.missCount()).put("cache_evictions", cache.evictionCount())
        json.put("hardware", Build.HARDWARE).put("api", Build.VERSION.SDK_INT)
        val file = File(getExternalFilesDir(null) ?: filesDir, "shelf-benchmark-$label.json")
        file.writeText(json.toString(2), Charsets.UTF_8)
        return file
    }

    override fun onDestroy() {
        if (::metricsThread.isInitialized) metricsThread.quitSafely()
        if (::session.isInitialized) session.close()
        super.onDestroy()
    }
}
