package com.watchreader.phone

import android.app.Service
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.ParcelFileDescriptor
import android.os.RemoteException
import java.util.concurrent.Executors
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Untrusted PDF bytes stay in an isolated process; give it just the read-only file handle. */
internal class PdfPageService : Service() {
    private val worker = Executors.newSingleThreadExecutor()
    private var renderer: PdfRenderer? = null

    private val inbox = Messenger(Handler(Looper.getMainLooper()) { incoming ->
        val reply = incoming.replyTo ?: return@Handler true
        val kind = incoming.what
        val pageIndex = incoming.arg1
        val generation = incoming.arg2
        val fd = if (kind == OPEN) incoming.data.getParcelableCompat<ParcelFileDescriptor>(SOURCE) else null
        worker.execute {
            var bitmap: Bitmap? = null
            try {
                when (kind) {
                    OPEN -> {
                        renderer?.close()
                        renderer = null
                        val source = fd ?: error("缺少 PDF 文件")
                        val opened = try { PdfRenderer(source) } catch (e: Exception) {
                            source.close()
                            throw e
                        }
                        renderer = opened
                        if (opened.pageCount < 1) error("PDF 没有页面")
                        reply.send(Message.obtain(null, OPENED, opened.pageCount, 0))
                    }
                    RENDER -> {
                        val ready = renderer ?: error("PDF 尚未打开")
                        val frame = ready.openPage(pageIndex).use { page ->
                            val width = page.width.coerceAtLeast(1)
                            val height = page.height.coerceAtLeast(1)
                            val fit = minOf(1760.0 / width, 2400.0 / height, sqrt(3_000_000.0 / width / height))
                            Bitmap.createBitmap(
                                (width * fit).roundToInt().coerceAtLeast(1),
                                (height * fit).roundToInt().coerceAtLeast(1),
                                Bitmap.Config.ARGB_8888,
                            ).also {
                                bitmap = it
                                it.eraseColor(Color.WHITE)
                                page.render(it, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                            }
                        }
                        reply.send(Message.obtain(null, PAGE, pageIndex, generation).apply {
                            data = Bundle().apply { putParcelable(FRAME, frame) }
                        })
                    }
                }
            } catch (_: RemoteException) {
                // The reader has already closed.
            } catch (error: Exception) {
                val description = if (error is SecurityException) "暂不支持需要密码的 PDF" else
                    if (kind == OPEN) "无法打开 PDF，文件可能不完整" else "无法渲染这一页"
                try {
                    reply.send(Message.obtain(null, FAILED, kind, generation).apply {
                        data = Bundle().apply { putString(ERROR, description) }
                    })
                } catch (_: RemoteException) { }
            } finally {
                // Messenger has already marshalled the frame; the receiver owns its copy.
                bitmap?.recycle()
            }
        }
        true
    })

    override fun onBind(intent: Intent?): IBinder = inbox.binder

    override fun onDestroy() {
        worker.execute {
            renderer?.close()
            renderer = null
        }
        worker.shutdown()
        super.onDestroy()
    }

    companion object {
        const val OPEN = 1
        const val OPENED = 2
        const val RENDER = 3
        const val PAGE = 4
        const val FAILED = 5
        const val SOURCE = "source"
        const val FRAME = "frame"
        const val ERROR = "error"
    }
}

@Suppress("DEPRECATION")
internal inline fun <reified T : android.os.Parcelable> Bundle.getParcelableCompat(key: String): T? =
    if (android.os.Build.VERSION.SDK_INT >= 33) getParcelable(key, T::class.java)
    else getParcelable<T>(key)
