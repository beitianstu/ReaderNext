package com.watchreader.fanqie

import android.app.Activity
import android.graphics.Bitmap
import android.net.http.SslError
import android.os.Bundle
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.watchreader.phone.ReadingAppTheme
import com.watchreader.phone.ReadingAppearance
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ui.feice.mochi.basic.MochiBarButton
import ui.feice.mochi.basic.MochiButton
import ui.feice.mochi.basic.Text
import ui.feice.mochi.navigation.MochiTitleBar
import ui.feice.mochi.theme.MochiDefaults
import ui.feice.mochi.utils.mochiEnableEdgeToEdge

/** Private activity: the trusted setup page is the only production entry point. */
class CookieLoginActivity : ComponentActivity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var browser: WebView? = null
    private var busy by mutableStateOf(false)
    private var ready by mutableStateOf(false)
    private var status by mutableStateOf("正在准备临时登录页面…")
    private var desktop by mutableStateOf(true)
    private var closing = false
    private var webSessionStarted = false
    private var defaultAgent = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        mochiEnableEdgeToEdge()
        super.onCreate(savedInstanceState)
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() { exit(false) }
        })
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        setContent {
            // WebView must not enter glass sampling/offscreen rendering on Vulkan devices.
            ReadingAppTheme(intent.getStringExtra(ReadingAppearance.KEY_THEME), allowGlass = false) {
                Column(Modifier.fillMaxSize().background(MochiDefaults.groupedBackground()).navigationBarsPadding().imePadding()) {
                    MochiTitleBar(
                        title = "官网登录",
                        subtitle = "fanqienovel.com",
                        navigationIcon = { MochiBarButton("取消", enabled = !busy, onClick = { exit(false) }) },
                        actions = {
                            MochiBarButton(if (desktop) "手机版" else "桌面版", enabled = ready && !busy, onClick = { switchMode() })
                        },
                    )
                    Text(status, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp))
                    AndroidView(
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        factory = { context ->
                            FrameLayout(context).also { container ->
                                val view = try { WebView(context) } catch (_: Exception) {
                                    status = "无法启动系统 WebView，请先安装或更新 Android System WebView"
                                    return@also
                                }
                                container.addView(view, FrameLayout.LayoutParams(-1, -1))
                                browser = view
                                webSessionStarted = true
                                configure(view)
                                // Do not inherit stale login state from an interrupted previous attempt.
                                CookieManager.getInstance().removeAllCookies {
                                    WebStorage.getInstance().deleteAllData()
                                    if (!closing && !isDestroyed) {
                                        ready = true
                                        view.loadUrl(WebLoginSession.HOME)
                                    }
                                }
                            }
                        },
                    )
                    MochiButton(
                        onClick = { saveLogin() },
                        enabled = ready && !busy,
                        modifier = Modifier.fillMaxWidth().padding(12.dp),
                    ) { Text(if (busy) "正在保存…" else "保存登录") }
                }
            }
        }
    }

    @Suppress("SetJavaScriptEnabled")
    private fun configure(view: WebView) {
        defaultAgent = view.settings.userAgentString
        view.settings.apply {
            javaScriptEnabled = true // Official login and captcha require JavaScript; no native JS bridge.
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            cacheMode = WebSettings.LOAD_NO_CACHE
            setSupportMultipleWindows(false)
            javaScriptCanOpenWindowsAutomatically = false
            safeBrowsingEnabled = true
            builtInZoomControls = true
            displayZoomControls = false
        }
        applyDisplayMode(view)
        CookieManager.getInstance().apply {
            setAcceptCookie(true)
            setAcceptThirdPartyCookies(view, false)
        }
        view.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                if (!request.isForMainFrame) return false
                return blocked(request.url.toString())
            }

            @Deprecated("Legacy WebView callback")
            override fun shouldOverrideUrlLoading(view: WebView, url: String): Boolean = blocked(url)

            override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                if (!WebLoginSession.allowed(url)) {
                    view.stopLoading()
                    status = "仅支持番茄官网内登录；请返回官网使用手机号登录"
                } else {
                    status = "请在官网手动登录（验证码自行完成），成功后点击下方保存登录"
                }
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame) status = "官网加载失败，请检查网络后切换版式重试"
            }

            override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) {
                handler.cancel()
                status = "官网安全连接失败，请检查网络或系统时间后重试"
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                ready = false
                destroyBrowser()
                status = "网页进程已退出，请取消后重新打开登录页"
                return true
            }
        }
        // Downloads, file choosers, external app links and permission requests are not handled.
    }

    private fun blocked(url: String): Boolean {
        if (WebLoginSession.allowed(url)) return false
        status = "仅支持番茄官网内登录；请使用官网手机号登录"
        return true
    }

    private fun switchMode() {
        if (!ready || busy || closing) return
        val view = browser ?: return
        desktop = !desktop
        applyDisplayMode(view)
        // Preserve this attempt's cookies; changing layout must not discard a completed login.
        view.loadUrl(WebLoginSession.HOME)
    }

    private fun applyDisplayMode(view: WebView) {
        view.settings.apply {
            userAgentString = if (desktop) {
                // Retain the installed WebView's actual engine version.
                "Mozilla/5.0 (X11; Linux x86_64)" + defaultAgent.substringAfter(')')
                    .replace(" Version/4.0", "").replace(" Mobile", "")
            } else defaultAgent
            useWideViewPort = desktop
            loadWithOverviewMode = desktop
        }
    }

    private fun saveLogin() {
        if (!ready || busy || closing) return
        val url = browser?.url
        busy = true
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    WebLoginSession.save(CookieManager.getInstance(), CredentialStore(this@CookieLoginActivity), url)
                }
                exit(true)
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                status = if (t is IllegalStateException) "还未找到登录 Cookie，请完成官网登录后重试"
                    else "加密保存失败，请重试；原账号保持不变"
                busy = false
            }
        }
    }

    private fun destroyBrowser() {
        browser?.let { view ->
            browser = null
            view.stopLoading()
            (view.parent as? ViewGroup)?.removeView(view)
            view.clearCache(true)
            view.clearHistory()
            view.destroy()
        }
    }

    private fun exit(saved: Boolean) {
        if (closing || (busy && !saved)) return
        closing = true
        busy = true
        ready = false
        destroyBrowser()
        if (!webSessionStarted) {
            setResult(Activity.RESULT_CANCELED)
            finish()
            return
        }
        WebStorage.getInstance().deleteAllData()
        CookieManager.getInstance().removeAllCookies {
            CookieManager.getInstance().flush()
            setResult(if (saved) Activity.RESULT_OK else Activity.RESULT_CANCELED)
            finish()
        }
    }

    override fun onDestroy() {
        destroyBrowser()
        if (!closing && webSessionStarted) {
            WebStorage.getInstance().deleteAllData()
            CookieManager.getInstance().removeAllCookies { CookieManager.getInstance().flush() }
        }
        scope.cancel()
        super.onDestroy()
    }
}
