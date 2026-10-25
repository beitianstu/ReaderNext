package com.watchreader.phone

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.withFrameNanos
import com.watchreader.fanqie.ReaderPlugin.*
import ui.feice.mochi.effect.overscroll.ProvideMochiOverscroll
import ui.feice.mochi.navigation.rememberMochiNavigator

/** Offline visual regression fixture. It cannot appear in a release APK. */
class DetailPreviewActivity : ComponentActivity() {
    private lateinit var controller: FanqieController
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        controller = FanqieController(this)
        state("started", true)
        state("snapshotLoaded", true)
        setContent {
            ReadingAppTheme {
                ProvideMochiOverscroll {
                    val nav = rememberMochiNavigator("book")
                    controller.FanqieContent(nav) { finish() }
                    LaunchedEffect(Unit) {
                        // Allow the initial account/session effect to finish before installing test state.
                        withFrameNanos { }
                        val book = BookInfo("12345", "用于验证详情排版的长篇小说", "合成作者")
                        val details = BookDetails(book, "仅用于离线界面验证，不连接账号或网络。这是一段较长的简介，应当默认折叠，展开之后可以读完，切换书籍时恢复折叠状态。".repeat(12), "", "第一章（错误接口样本）", 3)
                        val bitmap = Bitmap.createBitmap(252, 360, Bitmap.Config.ARGB_8888)
                        val canvas = Canvas(bitmap)
                        canvas.drawColor(Color.rgb(48, 92, 110))
                        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 24f }
                        canvas.drawText("READER NEXT", 22f, 70f, paint)
                        canvas.drawText("COVER PREVIEW", 22f, 300f, paint)
                        state("selected", book)
                        state("details", details)
                        state("chapters", listOf(ChapterInfo("1", "第一章 开始", ""), ChapterInfo("2", "第二章 阅读到这里", ""), ChapterInfo("3", "第三章 最新章节", "")))
                        state("coverThumb", bitmap)
                        state("resumeProgress", ReadingProgress(book.id, "2", 1, 0, 0, 1, 1000, .5, .5, "", false))
                        state("progressChapterId", "2")
                        state("hasKnownProgress", true)
                        state("syncStatus", "已读取云端进度")
                        // Keep enlarged-cover lookup offline: the deliberately empty URL falls back to the shown thumbnail.
                        val sessionField = FanqieController::class.java.getDeclaredField("session").apply { isAccessible = true }
                        val session = sessionField.get(controller)
                        val cacheField = FanqieSession::class.java.getDeclaredField("detailsCache").apply { isAccessible = true }
                        @Suppress("UNCHECKED_CAST")
                        (cacheField.get(session) as MutableMap<String, BookDetails>)[book.id] = details
                    }
                }
            }
        }
    }
    private fun state(name: String, value: Any?) {
        val field = FanqieController::class.java.getDeclaredField(name + "\$delegate").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        (field.get(controller) as MutableState<Any?>).value = value
    }
    override fun onDestroy() { controller.close(); super.onDestroy() }
}
