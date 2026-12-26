package com.watchreader.phone

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.graphics.Bitmap
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.ParcelFileDescriptor
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import com.watchreader.Book
import ui.feice.mochi.basic.MochiBarButton
import ui.feice.mochi.basic.MochiSheet
import ui.feice.mochi.basic.MochiSheetContent
import ui.feice.mochi.basic.MochiSheetDetent
import ui.feice.mochi.basic.MochiSheetHeader
import ui.feice.mochi.basic.Text
import ui.feice.mochi.basic.rememberMochiSheetState
import ui.feice.mochi.list.MochiListRow
import ui.feice.mochi.list.MochiListSection
import ui.feice.mochi.list.MochiListSliderRow
import ui.feice.mochi.navigation.MochiBackButton
import ui.feice.mochi.navigation.MochiTitleBar
import ui.feice.mochi.theme.MochiDefaults
import ui.feice.mochi.theme.MochiTheme
import ui.feice.mochi.utils.mochiEnableEdgeToEdge
import java.io.File
import kotlin.math.roundToInt

class PdfReaderActivity : ComponentActivity() {
    private val prefs by lazy { getSharedPreferences(PhoneLibrary.PREFS, Context.MODE_PRIVATE) }
    private var source: File? = null
    private var bound = false
    private var server: Messenger? = null
    private var count by mutableIntStateOf(0)
    private var page by mutableIntStateOf(0)
    private val meter by lazy { ReadingHistory.meter(this) }
    private var frame by mutableStateOf<Bitmap?>(null)
    private var error by mutableStateOf<String?>(null)
    private var generation = 0
    private var pending = false
    private var closed = false

    private val receiver = Messenger(Handler(Looper.getMainLooper()) { response ->
        if (closed) return@Handler true
        when (response.what) {
            PdfPageService.OPENED -> {
                count = response.arg1
                source?.let { moveTo(prefs.getInt(PdfProgress.pageKey(it), 0)) }
            }
            PdfPageService.PAGE -> {
                pending = false
                if (response.arg2 == generation) {
                    frame = response.data.getParcelableCompat<Bitmap>(PdfPageService.FRAME)
                    if (frame == null) error = "无法显示这一页" else savePosition()
                } else requestFrame()
            }
            PdfPageService.FAILED -> {
                pending = false
                if (response.arg1 == PdfPageService.OPEN || response.arg2 == generation) {
                    error = response.data.getString(PdfPageService.ERROR) ?: "无法读取 PDF"
                } else requestFrame()
            }
        }
        true
    })

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            if (closed || binder == null) return
            server = Messenger(binder)
            val file = source ?: return
            try {
                ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
                    server?.send(Message.obtain(null, PdfPageService.OPEN).apply {
                        replyTo = receiver
                        data = Bundle().apply { putParcelable(PdfPageService.SOURCE, fd) }
                    })
                }
            } catch (_: Exception) { error = "无法读取 PDF 文件" }
        }
        override fun onServiceDisconnected(name: ComponentName?) { rendererUnavailable() }
        override fun onBindingDied(name: ComponentName?) { rendererUnavailable() }
        override fun onNullBinding(name: ComponentName?) { rendererUnavailable() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        mochiEnableEdgeToEdge()
        source = intent.getStringExtra(PhoneReaderActivity.EXTRA_PATH)?.let(::File)
        setContent {
            ReadingAppTheme {
                PdfContent(Book.parseName(source?.name.orEmpty())[0].ifEmpty { "PDF" })
            }
        }
        if (source == null) error = "缺少 PDF 文件"
        else {
            bound = bindService(Intent(this, PdfPageService::class.java), connection, Context.BIND_AUTO_CREATE)
            if (!bound) rendererUnavailable()
        }
    }

    private fun rendererUnavailable() {
        server = null
        pending = false
        error = "PDF 渲染服务已中断，请重新打开"
    }

    private fun moveTo(index: Int) {
        if (count < 1 || server == null) return
        val next = index.coerceIn(0, count - 1)
        if (next == page && (pending || frame != null)) return
        page = next
        frame = null
        error = null
        generation++
        requestFrame()
    }

    private fun requestFrame() {
        val target = server ?: return
        if (pending) return
        pending = true
        try {
            target.send(Message.obtain(null, PdfPageService.RENDER, page, generation).apply { replyTo = receiver })
        } catch (_: Exception) { rendererUnavailable() }
    }

    private fun savePosition() {
        val file = source ?: return
        prefs.edit().putInt(PdfProgress.pageKey(file), page)
            .putFloat(PdfProgress.percentKey(file), 100f * (page + 1) / count).apply()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (server != null && count > 1 && error == null) {
            val enabled = prefs.getBoolean(
                ReadingAppearance.KEY_VOLUME_PAGE_TURN,
                ReadingAppearance.DEFAULT_VOLUME_PAGE_TURN,
            )
            val action = ReadingAppearance.volumeKeyPageAction(
                enabled = enabled,
                keyCode = event.keyCode,
                volumeUpCode = KeyEvent.KEYCODE_VOLUME_UP,
                volumeDownCode = KeyEvent.KEYCODE_VOLUME_DOWN,
            )
            if (action != VolumeKeyPageAction.NONE) {
                if (event.action == KeyEvent.ACTION_DOWN) {
                    moveTo(if (action == VolumeKeyPageAction.NEXT) page + 1 else page - 1)
                }
                return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onResume() {
        super.onResume()
        meter.foreground(true)
    }

    override fun onPause() {
        meter.foreground(false)
        super.onPause()
    }

    override fun onDestroy() {
        closed = true
        if (bound) unbindService(connection)
        server = null
        frame = null
        super.onDestroy()
    }

    @Composable
    private fun PdfContent(title: String) {
        val seek = rememberMochiSheetState(listOf(MochiSheetDetent.Medium))
        var draft by remember { mutableIntStateOf(0) }
        var seeking by remember { mutableStateOf(false) }
        val readable = !seeking && frame != null && error == null
        androidx.compose.runtime.LaunchedEffect(readable, page) {
            if (readable) source?.let { meter.page(Book.cacheId(it), page.toString(), 0) }
            meter.visible(readable)
        }
        val available = server != null && count > 0
        Column(Modifier.fillMaxSize().background(MochiDefaults.groupedBackground()).navigationBarsPadding()) {
            MochiTitleBar(
                title,
                subtitle = if (count > 0) "第 ${page + 1} / $count 页" else "PDF",
                navigationIcon = { MochiBackButton(onClick = { finish() }) },
                actions = if (available && count > 1) {
                    { MochiBarButton("跳页", onClick = { draft = page; seeking = true; seek.show() }) }
                } else null,
            )
            Box(Modifier.weight(1f).fillMaxWidth().clipToBounds(), contentAlignment = Alignment.Center) {
                val ready = frame
                val failure = error
                when {
                    failure != null -> MochiListSection(modifier = Modifier.padding(16.dp)) {
                        MochiListRow("无法显示 PDF", subtitle = failure)
                    }
                    ready == null -> Text(if (count == 0) "正在打开 PDF…" else "正在加载第 ${page + 1} 页…",
                        style = MochiTheme.textStyles.bodyLarge)
                    else -> ZoomablePdf(ready, page)
                }
            }
            if (count > 1) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    MochiBarButton("上一页", enabled = available && page > 0, onClick = { moveTo(page - 1) })
                    MochiBarButton("下一页", enabled = available && page < count - 1, onClick = { moveTo(page + 1) })
                }
            }
        }
        if (count > 1) {
            MochiSheet(state = seek, onDismiss = { seeking = false; seek.hide() }) {
                MochiSheetHeader("跳到指定页", actions = {
                    MochiBarButton("跳转", onClick = { moveTo(draft); seeking = false; seek.hide() })
                })
                MochiSheetContent {
                    MochiListSection {
                        MochiListSliderRow(title = "页码", valueText = (draft + 1).toString(),
                            value = draft.toFloat(), onValueChange = { draft = it.roundToInt().coerceIn(0, count - 1) },
                            valueRange = 0f..(count - 1).toFloat())
                    }
                }
            }
        }
    }
}

@Composable
private fun ZoomablePdf(frame: Bitmap, page: Int) {
    val image = remember(frame) { frame.asImageBitmap() }
    var scale by remember(frame) { mutableStateOf(1f) }
    var offset by remember(frame) { mutableStateOf(Offset.Zero) }
    Box(
        Modifier.fillMaxSize().pointerInput(frame) {
            detectTransformGestures { centroid, pan, zoom, _ ->
                val old = scale
                val next = (old * zoom).coerceIn(1f, 4f)
                if (next == 1f) {
                    offset = Offset.Zero
                } else {
                    val ratio = next / old
                    val center = Offset(size.width / 2f, size.height / 2f)
                    val moved = (offset - (centroid - center)) * ratio + (centroid - center) + pan
                    val fit = minOf(size.width.toFloat() / frame.width, size.height.toFloat() / frame.height)
                    val limitX = ((frame.width * fit * next - size.width) / 2f).coerceAtLeast(0f)
                    val limitY = ((frame.height * fit * next - size.height) / 2f).coerceAtLeast(0f)
                    offset = Offset(moved.x.coerceIn(-limitX, limitX), moved.y.coerceIn(-limitY, limitY))
                }
                scale = next
            }
        },
    ) {
        Image(image, contentDescription = "PDF 第 ${page + 1} 页", contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxSize().graphicsLayer {
                scaleX = scale
                scaleY = scale
                translationX = offset.x
                translationY = offset.y
            })
    }
}
