package com.watchreader.phone

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Bundle
import android.util.LruCache
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.MutableState
import com.watchreader.fanqie.ReaderPlugin.BookInfo
import com.watchreader.fanqie.ReaderPlugin.ShelfGroup
import kotlinx.coroutines.*
import org.json.JSONObject
import ui.feice.mochi.effect.overscroll.ProvideMochiOverscroll
import ui.feice.mochi.navigation.rememberMochiNavigator
import java.io.File

/** Real controller/group/filter/sort UI, synthetic covers; no account/network. Debug only. */
class ShelfControlsPreviewActivity : ComponentActivity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var controller: FanqieController
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        controller = FanqieController(this)
        val books = List(60) { BookInfo("controls-${it + 1}", "封面测试 ${it + 1}", "离线样本") }
        state("started", true)
        state("snapshotLoaded", true)
        state("groups", listOf(ShelfGroup("fixture", "控件与封面复用测试", books.size)))
        state("shelf", books)
        state("groupId", "fixture")
        // Seed the real group cache so activation needs no network refresh.
        val type = FanqieController::class.java.declaredClasses.single { it.simpleName == "GroupCache" }
        val ctor = type.declaredConstructors.single().apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val groups = field(controller, "groupCache") as MutableMap<String, Any>
        groups["fixture"] = ctor.newInstance(books, "", false, System.currentTimeMillis())
        val session = field(controller, "session") as FanqieSession
        val cacheField = FanqieSession::class.java.getDeclaredField("thumbCache").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val cache = cacheField.get(session) as LruCache<String, Bitmap>
        val originals = books.associate { book ->
            val bitmap = Bitmap.createBitmap(126, 180, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            canvas.drawColor(Color.rgb(40 + book.id.hashCode().and(127), 92, 110))
            canvas.drawText(book.id.substringAfter('-'), 16f, 90f,
                Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 26f })
            cache.put(book.id, bitmap)
            book.id to bitmap
        }
        setContent {
            ReadingAppTheme {
                ProvideMochiOverscroll {
                    val nav = rememberMochiNavigator("group/fixture")
                    controller.FanqieContent(nav) { finish() }
                }
            }
        }
        scope.launch {
            // Use LruCache counters and bitmap identity, not recompose counts, to detect reloads.
            while (isActive) {
                delay(1000)
                val snapshot = cache.snapshot()
                val result = JSONObject().put("seeded", originals.size).put("puts", cache.putCount())
                    .put("hits", cache.hitCount()).put("misses", cache.missCount())
                    .put("evictions", cache.evictionCount())
                    .put("same_bitmaps", originals.count { (id, bitmap) -> snapshot[id] === bitmap })
                withContext(Dispatchers.IO) {
                    File(getExternalFilesDir(null), "shelf-controls-cache.json").writeText(result.toString())
                }
            }
        }
    }
    private fun field(instance: Any, name: String): Any? = instance.javaClass.getDeclaredField(name)
        .apply { isAccessible = true }.get(instance)
    private fun state(name: String, value: Any?) {
        @Suppress("UNCHECKED_CAST")
        (field(controller, name + "$" + "delegate") as MutableState<Any?>).value = value
    }
    override fun onDestroy() { scope.cancel(); controller.close(); super.onDestroy() }
}
