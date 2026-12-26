package com.watchreader.phone

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.graphics.toArgb
import ui.feice.mochi.theme.MochiTheme
import androidx.compose.ui.viewinterop.AndroidView
import com.watchreader.Book
import com.watchreader.ReaderView
import java.io.File
import ui.feice.mochi.utils.mochiEnableEdgeToEdge

/** Synthetic reading content only. Never reads the real library, preferences, account, or network. */
class ReaderHeaderPreviewActivity : ComponentActivity() {
    lateinit var reader: ReaderView
    var controls by mutableStateOf(false)
    var surfaceStyle by mutableStateOf(AppAppearance.SOLID)
    var hasGlass: Boolean = false
    var materialBackground: Int = 0
    override fun onCreate(savedInstanceState: Bundle?) {
        mochiEnableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val legacy = intent.getBooleanExtra("legacyFixedInset", false)
        val scale = intent.getFloatExtra("headerFontScale", 3f)
        surfaceStyle = AppAppearance.normalizeStyle(intent.getStringExtra("surfaceStyle"))
        val text = ("ÉÁÅ 验证首行完整显示 Verities\n第二行不应被页眉挡住。\n".repeat(120))
        val lines = ArrayList<IntArray>()
        var at = 0
        for (line in text.split('\n')) { lines += intArrayOf(at, at + line.length); at += line.length + 1 }
        val book = Book(File(cacheDir, "header-inset-synthetic.txt"), text.length.toLong(), 1L,
            "首行裁剪回归", "", "UTF-8", text, lines.toTypedArray(), 0L)
        reader = ReaderView(this).apply {
            setPhoneLayout(true); setChromeVisible(false); setPhoneContentInsets(78f, 30f)
            setFontSize(30); setBook(book)
            setReadingColors(0xfffff7eb.toInt(), 0xff26201c.toInt(), 0xff72665c.toInt(), 0xff925449.toInt())
            if (intent.getBooleanExtra("enterAtEnd", false)) restoreToEnd()
        }
        setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, scale)) {
                ReadingAppTheme("paper", styleKey = surfaceStyle, scrollBlur = false) {
                    val currentGlass = MochiTheme.materials.bar != null
                    val currentBackground = MochiTheme.colorScheme.background.toArgb()
                    SideEffect {
                        hasGlass = currentGlass
                        materialBackground = currentBackground
                    }
                    ReadingSystemBars(true)
                    ReaderPage(title = "首行裁剪回归", subtitle = "合成样本", onBack = { finish() },
                        controlsVisible = controls,
                        onToc = {}, onDisplay = {}, onSeek = {}, onPrevPage = {}, onNextPage = {},
                        readerContent = { top -> AndroidView(
                            factory = { reader.apply { if (!legacy) setPhoneContentInsets(top, 30f) } },
                            update = { if (!legacy) it.setPhoneContentInsets(top, 30f) },
                            modifier = Modifier.fillMaxSize()) })
                }
            }
        }
    }
}
