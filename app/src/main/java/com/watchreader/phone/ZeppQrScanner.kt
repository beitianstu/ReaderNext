package com.watchreader.phone

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.ImageFormat
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import android.view.TextureView
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import java.util.concurrent.atomic.AtomicBoolean
import ui.feice.mochi.basic.MochiBarButton
import ui.feice.mochi.basic.MochiButton
import ui.feice.mochi.basic.Text
import ui.feice.mochi.theme.MochiTheme

/**
 * Lightweight Camera2 QR scanner for Zepp watch pairing codes (`RN:<port>:<key>`).
 * Uses zero third-party camera/ML dependencies and works offline on any Android 10+ device.
 */
@Composable
internal fun ZeppQrScannerOverlay(
    onScanned: (ZeppPair) -> Unit,
    onManualInput: () -> Unit,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    var hasPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        )
    }
    var cameraError by remember { mutableStateOf<String?>(null) }

    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        hasPermission = granted
        if (!granted) cameraError = "未授权相机权限，请使用下方手动输入配对码"
    }

    LaunchedEffect(Unit) {
        if (!hasPermission) launcher.launch(Manifest.permission.CAMERA)
    }
    BackHandler(onBack = onClose)

    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
    ) {
        if (hasPermission && cameraError == null) {
            Camera2QrPreview(
                context = context,
                onScanned = onScanned,
                onError = { cameraError = it },
                modifier = Modifier.fillMaxSize(),
            )
            // Centered viewfinder frame
            Box(
                Modifier
                    .align(Alignment.Center)
                    .size(240.dp)
                    .border(2.dp, Color.White.copy(alpha = 0.85f), RoundedCornerShape(16.dp))
            )
        } else {
            Column(
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(horizontal = 32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    cameraError ?: "正在请求相机权限…",
                    style = MochiTheme.textStyles.bodyLarge,
                    color = Color.White,
                )
            }
        }

        // Top bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MochiBarButton("关闭", onClick = onClose)
            Text("扫描手表配对二维码", style = MochiTheme.textStyles.titleSmall, color = Color.White)
            Spacer(Modifier.size(56.dp))
        }

        // Bottom hint & manual code button
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 24.dp, vertical = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                "在手表 WatchReader「接收 → 扫码配对」页面对准二维码",
                style = MochiTheme.textStyles.bodySmall,
                color = Color.White.copy(alpha = 0.85f),
            )
            Spacer(Modifier.height(14.dp))
            MochiButton(onClick = onManualInput, modifier = Modifier.fillMaxWidth()) {
                Text("手动输入配对码", style = MochiTheme.textStyles.bodyLarge)
            }
        }
    }
}

@SuppressLint("MissingPermission")
@Composable
private fun Camera2QrPreview(
    context: Context,
    onScanned: (ZeppPair) -> Unit,
    onError: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val delivered = remember { AtomicBoolean(false) }
    val busy = remember { AtomicBoolean(false) }
    val state = remember { Camera2Holder() }

    DisposableEffect(Unit) {
        onDispose { state.release() }
    }

    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            TextureView(ctx).apply {
                surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                    override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
                        state.open(context, surface, onError) { luma, w, h, rowStride ->
                            if (delivered.get() || !busy.compareAndSet(false, true)) return@open
                            try {
                                val text = ZeppQrDecoder.decodeLuma(luma, w, h, rowStride)
                                val pair = text?.let { parsePairInput(it) }?.copy(pairedByQr = true)
                                if (pair != null && delivered.compareAndSet(false, true)) {
                                    post { onScanned(pair) }
                                }
                            } finally {
                                busy.set(false)
                            }
                        }
                    }

                    override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {}
                    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
                        state.release()
                        return true
                    }

                    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {}
                }
            }
        },
    )
}

private class Camera2Holder {
    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var reader: ImageReader? = null
    private var previewSurface: Surface? = null
    private var lastAnalyzeMs = 0L

    @SuppressLint("MissingPermission")
    fun open(
        context: Context,
        surfaceTexture: SurfaceTexture,
        onError: (String) -> Unit,
        onFrame: (ByteArray, Int, Int, Int) -> Unit,
    ) {
        release()
        val manager = context.getSystemService(CameraManager::class.java)
        if (manager == null) {
            onError("此设备不支持相机服务")
            return
        }
        val cameraId = runCatching {
            manager.cameraIdList.firstOrNull { id ->
                manager.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING) ==
                    CameraCharacteristics.LENS_FACING_BACK
            } ?: manager.cameraIdList.firstOrNull()
        }.getOrNull()
        if (cameraId == null) {
            onError("未找到可用摄像头，请使用手动输入配对码")
            return
        }

        val bg = HandlerThread("zepp-qr-camera").also { it.start() }
        val bgHandler = Handler(bg.looper)
        thread = bg
        handler = bgHandler

        val imageReader = ImageReader.newInstance(640, 480, ImageFormat.YUV_420_888, 2)
        reader = imageReader
        imageReader.setOnImageAvailableListener({ r ->
            val image = r.acquireLatestImage() ?: return@setOnImageAvailableListener
            try {
                val now = System.currentTimeMillis()
                if (now - lastAnalyzeMs < 150L) return@setOnImageAvailableListener
                lastAnalyzeMs = now
                val plane = image.planes[0]
                val buf = plane.buffer
                val bytes = ByteArray(buf.remaining())
                buf.get(bytes)
                onFrame(bytes, image.width, image.height, plane.rowStride)
            } finally {
                image.close()
            }
        }, bgHandler)

        surfaceTexture.setDefaultBufferSize(640, 480)
        val preview = Surface(surfaceTexture)
        previewSurface = preview

        try {
            manager.openCamera(cameraId, object : CameraDevice.StateCallback() {
                override fun onOpened(cam: CameraDevice) {
                    device = cam
                    try {
                        @Suppress("DEPRECATION")
                        cam.createCaptureSession(
                            listOf(preview, imageReader.surface),
                            object : CameraCaptureSession.StateCallback() {
                                override fun onConfigured(cap: CameraCaptureSession) {
                                    session = cap
                                    try {
                                        val req = cam.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                                            addTarget(preview)
                                            addTarget(imageReader.surface)
                                            set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                                        }.build()
                                        cap.setRepeatingRequest(req, null, bgHandler)
                                    } catch (_: Exception) {
                                        onError("启动相机预览失败")
                                    }
                                }

                                override fun onConfigureFailed(cap: CameraCaptureSession) {
                                    onError("相机配置失败，请使用手动输入配对码")
                                }
                            },
                            bgHandler,
                        )
                    } catch (_: Exception) {
                        onError("创建相机会话失败")
                    }
                }

                override fun onDisconnected(cam: CameraDevice) {
                    cam.close()
                }

                override fun onError(cam: CameraDevice, error: Int) {
                    cam.close()
                    onError("打开相机失败（错误码 $error）")
                }
            }, bgHandler)
        } catch (_: Exception) {
            onError("无法访问相机，请使用手动输入配对码")
        }
    }

    fun release() {
        runCatching { session?.close() }
        runCatching { device?.close() }
        runCatching { reader?.close() }
        runCatching { previewSurface?.release() }
        runCatching { thread?.quitSafely() }
        session = null
        device = null
        reader = null
        previewSurface = null
        thread = null
        handler = null
    }
}
