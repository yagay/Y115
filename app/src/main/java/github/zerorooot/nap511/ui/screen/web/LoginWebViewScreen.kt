package github.zerorooot.nap511.ui.screen.web

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.net.http.SslError
import android.os.Message
import android.view.View
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.ArrowForward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import github.zerorooot.nap511.y115.DiagnosticsActivity
import github.zerorooot.nap511.y115.UnifiedLog
import github.zerorooot.nap511.y115.Y115Page
import kotlinx.coroutines.delay

private const val HOME = "https://115.com/"
private const val COOKIE_URL = "https://my.115.com/"
private const val MAX_WINDOWS = 8

// Keep main-frame navigation on known official HTTPS sites. HTTPS embedded resources
// and iframes are handled by Chromium without DOM rewriting or request interception.
private fun officialAddress(uri: Uri): Boolean {
    val host = uri.host.orEmpty().lowercase(java.util.Locale.ROOT)
    return uri.scheme.equals("https", ignoreCase = true) && uri.userInfo == null &&
        (uri.port == -1 || uri.port == 443) &&
        (host == "115.com" || host.endsWith(".115.com") ||
            host == "115vod.com" || host.endsWith(".115vod.com"))
}

private fun desktopAgent(mobile: String): String {
    val chrome = Regex("Chrome/[0-9.]+").find(mobile)?.value ?: return mobile
    return "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) $chrome Safari/537.36"
}

private fun completeCookie(manager: CookieManager): String? {
    val raw = manager.getCookie(COOKIE_URL).orEmpty()
    val names = raw.split(';').mapNotNull { pair ->
        pair.substringBefore('=').trim().takeIf {
            pair.contains('=') && pair.substringAfter('=').isNotBlank()
        }
    }.toSet()
    return raw.takeIf { names.containsAll(setOf("UID", "CID", "SEID")) }
}

private fun log(action: String, code: Int? = null, error: Throwable? = null) =
    UnifiedLog.event("web_login", action, code = code, error = error)

/** Owns the actual WebViewTransport window for the entire life of each popup. */
@SuppressLint("SetJavaScriptEnabled")
private class LoginBrowser(context: Context) : FrameLayout(context) {
    private val manager = CookieManager.getInstance()
    private val mobileAgent = WebSettings.getDefaultUserAgent(context)
    private val windows = mutableListOf<WebView>()
    private var disposed = false
    var desktop by mutableStateOf(true)
        private set
    var windowCount by mutableIntStateOf(0)
        private set
    var progress by mutableIntStateOf(0)
        private set
    var canBack by mutableStateOf(false)
        private set
    var canForward by mutableStateOf(false)
        private set
    var host by mutableStateOf("115.com")
        private set
    var errorText by mutableStateOf<String?>(null)
        private set
    private val active get() = windows.lastOrNull()

    init {
        WebView.setWebContentsDebuggingEnabled(false)
        manager.setAcceptCookie(true)
        createWindow().loadUrl(HOME)
        log("browser_open_desktop")
    }

    private fun sync() {
        if (disposed) return
        windowCount = windows.size
        val view = active
        progress = view?.progress ?: 100
        canBack = view?.canGoBack() == true
        canForward = view?.canGoForward() == true
        host = view?.url?.let(Uri::parse)?.takeIf(::officialAddress)?.host ?: "115.com"
    }

    private fun visible(view: WebView?) = !disposed && view === active

    private fun createWindow(): WebView {
        val view = WebView(context)
        view.settings.apply {
            javaScriptEnabled = true
            javaScriptCanOpenWindowsAutomatically = true
            setSupportMultipleWindows(true)
            domStorageEnabled = true
            useWideViewPort = true
            loadWithOverviewMode = true
            setSupportZoom(true)
            builtInZoomControls = true
            displayZoomControls = false
            cacheMode = WebSettings.LOAD_DEFAULT
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            allowFileAccess = false
            allowContentAccess = false
            userAgentString = if (desktop) desktopAgent(mobileAgent) else mobileAgent
        }
        manager.setAcceptThirdPartyCookies(view, true)

        view.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                if (!request.isForMainFrame) return false
                val uri = request.url
                if (officialAddress(uri) || uri.toString() == "about:blank") {
                    log("navigation_allowed")
                    return false
                }
                log("navigation_blocked")
                if (visible(view)) errorText = "已阻止非官方或非 HTTPS 网页跳转"
                return true
            }

            override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                // Also check redirects/POST navigations not covered by shouldOverrideUrlLoading.
                if (url != null && url != "about:blank" && !officialAddress(Uri.parse(url))) {
                    view.stopLoading()
                    log("navigation_blocked_start")
                    if (visible(view)) errorText = "已阻止非官方或非 HTTPS 网页跳转"
                    return
                }
                if (visible(view)) {
                    errorText = null
                    progress = 0
                    sync()
                }
                log("page_start")
            }

            override fun onPageFinished(view: WebView, url: String?) {
                manager.flush()
                if (visible(view)) sync()
                log("page_finish")
            }

            override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
                if (visible(view)) sync()
                log(if (isReload) "history_reload" else "history_update")
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                log(if (request.isForMainFrame) "main_error" else "resource_error", error.errorCode)
                if (request.isForMainFrame && visible(view)) {
                    errorText = "网页加载失败，请检查网络或 Android System WebView 后刷新"
                    progress = 100
                }
            }

            override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
                log(if (request.isForMainFrame) "main_http_error" else "resource_http_error", response.statusCode)
                if (request.isForMainFrame && visible(view)) errorText = "网页请求失败（HTTP ${response.statusCode}）"
            }

            override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) {
                handler.cancel()
                log("ssl_cancelled", error.primaryError)
                if (visible(view)) errorText = "证书验证失败，已取消连接"
            }
        }

        view.webChromeClient = object : WebChromeClient() {
            override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message): Boolean {
                if (disposed || view !in windows || windows.size >= MAX_WINDOWS) {
                    log("popup_rejected")
                    return false
                }
                val transport = resultMsg.obj as? WebView.WebViewTransport ?: return false
                val child = createWindow()
                transport.webView = child
                resultMsg.sendToTarget()
                log(if (isDialog) "popup_dialog_created" else "popup_created", windows.size)
                return true
            }

            override fun onCloseWindow(window: WebView) {
                if (windows.indexOf(window) > 0) closeWindow(window)
            }

            override fun onProgressChanged(view: WebView, newProgress: Int) {
                if (visible(view)) {
                    progress = newProgress
                    sync()
                }
            }

            // Return false to use WebView's own native JS dialogs and result handling.
            override fun onJsAlert(view: WebView, url: String?, message: String?, result: JsResult): Boolean {
                log("js_alert")
                return false
            }
            override fun onJsConfirm(view: WebView, url: String?, message: String?, result: JsResult): Boolean {
                log("js_confirm")
                return false
            }
            override fun onJsPrompt(view: WebView, url: String?, message: String?, defaultValue: String?, result: JsPromptResult): Boolean {
                log("js_prompt")
                return false
            }

            override fun onConsoleMessage(message: ConsoleMessage): Boolean {
                if (message.messageLevel() == ConsoleMessage.MessageLevel.ERROR)
                    log("javascript_error", message.lineNumber())
                return true // never log console text, source URL or credentials
            }
        }

        active?.visibility = View.INVISIBLE
        windows.add(view)
        addView(view, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        errorText = null
        sync()
        return view
    }

    private fun closeWindow(view: WebView) {
        if (!windows.remove(view)) return
        removeView(view)
        view.stopLoading()
        view.destroy()
        active?.visibility = View.VISIBLE
        manager.flush()
        errorText = null
        sync()
        log("popup_closed", windows.size)
    }

    fun back(): Boolean {
        val view = active ?: return false
        if (view.canGoBack()) {
            view.goBack()
            log("back")
            return true
        }
        if (windows.size > 1) {
            closeWindow(view)
            return true
        }
        return false
    }

    fun forward() { active?.takeIf { it.canGoForward() }?.goForward(); log("forward") }
    fun reload() { errorText = null; active?.reload(); log("reload") }
    fun closePopup() { if (windows.size > 1) active?.let(::closeWindow) }

    fun switchMode() {
        // Keep opener relationships and cookies. Do not reload hidden parent windows.
        desktop = !desktop
        val agent = if (desktop) desktopAgent(mobileAgent) else mobileAgent
        windows.forEach { it.settings.userAgentString = agent }
        reload()
        log(if (desktop) "mode_desktop" else "mode_mobile")
    }

    fun release() {
        if (disposed) return
        disposed = true
        manager.flush()
        windows.asReversed().forEach { view ->
            removeView(view)
            view.stopLoading()
            view.destroy()
        }
        windows.clear()
        log("browser_closed")
    }
}

@Composable
fun LoginWebViewScreen(
    onCookieCaptured: (String, (Boolean?) -> Unit) -> Unit,
    onClick: () -> Unit,
    autoValidate: Boolean = true
) {
    val context = LocalContext.current
    val manager = remember { CookieManager.getInstance() }
    var browser by remember { mutableStateOf<LoginBrowser?>(null) }
    var ready by remember { mutableStateOf(false) }
    var verifying by remember { mutableStateOf(false) }
    var lastAttempt by remember { mutableStateOf<String?>(null) }
    var status by remember { mutableStateOf("请在官方网页完成登录或验证") }
    val submit by rememberUpdatedState(onCookieCaptured)

    fun validate(cookie: String) {
        if (verifying) return
        verifying = true
        lastAttempt = cookie
        status = "正在验证账号，请稍候…"
        manager.flush()
        log("validation_start")
        submit(cookie) { success ->
            log(when (success) { true -> "validation_success"; false -> "validation_failed"; null -> "validation_delegated" })
            verifying = false
            status = when (success) {
                true -> "登录成功"
                false -> "登录尚未验证成功，请完成网页验证后重试"
                null -> "已提交登录凭据，请等待验证结果"
            }
        }
    }

    LaunchedEffect(browser) {
        val current = browser ?: return@LaunchedEffect
        var previous: String? = null
        var stablePolls = 0
        while (true) {
            val cookie = completeCookie(manager)
            val nextReady = cookie != null
            if (ready != nextReady) log(if (nextReady) "cookie_ready" else "cookie_missing")
            ready = nextReady
            stablePolls = if (cookie == previous) stablePolls + 1 else 0
            previous = cookie
            if (autoValidate && cookie != null && stablePolls >= 2 && !verifying && cookie != lastAttempt &&
                current.windowCount == 1 && current.progress >= 100 && current.errorText == null) {
                validate(cookie)
            }
            delay(1000)
        }
    }

    val back: () -> Unit = {
        if (!verifying && browser?.back() != true) onClick()
    }
    BackHandler(onBack = back)
    Y115Page("115 网页登录", onBack = back) {
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                IconButton(onClick = back, enabled = !verifying) {
                    Icon(Icons.Default.ArrowBack, contentDescription = "返回")
                }
                IconButton(onClick = { browser?.forward() }, enabled = browser?.canForward == true && !verifying) {
                    Icon(Icons.Default.ArrowForward, contentDescription = "前进")
                }
                IconButton(onClick = { browser?.reload() }, enabled = !verifying) {
                    Icon(Icons.Default.Refresh, contentDescription = "刷新")
                }
                TextButton(onClick = { browser?.switchMode() }, enabled = !verifying) {
                    Text(if (browser?.desktop != false) "电脑网页" else "手机网页")
                }
                IconButton(onClick = { onClick() }, enabled = !verifying) {
                    Icon(Icons.Default.Close, contentDescription = "关闭浏览器")
                }
            }
            if ((browser?.windowCount ?: 0) > 1) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("验证窗口 · ${browser?.windowCount ?: 0}", style = MaterialTheme.typography.bodyMedium)
                    TextButton(onClick = { browser?.closePopup() }, enabled = !verifying) { Text("关闭弹窗") }
                }
            }
            Text(browser?.host ?: "115.com", Modifier.padding(horizontal = 12.dp), style = MaterialTheme.typography.labelMedium)
            val progress = browser?.progress ?: 0
            if (progress < 100) LinearProgressIndicator(progress = { progress / 100f }, modifier = Modifier.fillMaxWidth())
            Text(browser?.errorText ?: status, Modifier.padding(horizontal = 12.dp, vertical = 4.dp), style = MaterialTheme.typography.bodySmall)
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton(onClick = { context.startActivity(Intent(context, DiagnosticsActivity::class.java)) }) { Text("诊断日志") }
                TextButton(enabled = !verifying, onClick = {
                    val cookie = completeCookie(manager)
                    if (cookie == null) {
                        status = "未检测到完整登录凭据，请先完成官方网页登录"
                        log("manual_cookie_missing")
                    } else validate(cookie)
                }) { Text(if (verifying) "正在验证…" else if (ready) "完成登录 / 重试" else "完成登录") }
            }
            AndroidView(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                factory = { LoginBrowser(it).also { host -> browser = host } },
                onRelease = { it.release(); browser = null }
            )
        }
    }
}
