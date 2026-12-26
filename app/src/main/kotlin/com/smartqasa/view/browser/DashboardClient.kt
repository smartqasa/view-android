package com.smartqasa.view.browser

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.net.http.SslError
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.core.Authorization
import com.smartqasa.view.core.Navigation
import java.io.ByteArrayInputStream

class DashboardClient(
    private val home: Dashboard,
    private val kiosk: Boolean,
    private val offline: () -> Boolean,
    private val loading: (Boolean) -> Unit,
    private val problem: (Problem) -> Unit,
    private val external: (Dashboard) -> Unit,
    private val blocked: () -> Unit,
    private val returned: ((String) -> Unit)? = null,
    private val openApp: ((String) -> Unit)? = null,
    private val routeChanged: (String) -> Unit = {},
    private val permitted: () -> Boolean = { true },
    private val missingDashboard: ((Dashboard) -> Unit)? = null,
) : WebViewClient() {

    @SuppressLint("SetJavaScriptEnabled") // HA requires JavaScript. Auth messages use a separate scoped listener.
    fun attach(view: WebView) {
        with(view.settings) {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(false)
        }
        CookieManager.getInstance().setAcceptThirdPartyCookies(view, false)
        view.webChromeClient = WebChromeClient()
        view.webViewClient = this
    }

    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
        if (!permitted()) {
            problem(Problem.NETWORK)
            return true
        }
        val url = request.url.toString()
        if (returned != null && url.startsWith(Authorization.RETURN)) {
            if (request.isForMainFrame && request.method == "GET" &&
                Dashboard.parse(view.url.orEmpty())?.origin == home.origin) returned.invoke(url)
            return true
        }
        if (request.url.scheme in setOf("app", "intent")) {
            if (request.isForMainFrame && request.hasGesture() && !request.isRedirect &&
                request.method == "GET" && openApp != null) openApp.invoke(url)
            else if (request.isForMainFrame) blocked()
            return true
        }
        if (!request.isForMainFrame) return false
        when (home.navigate(url, kiosk, request.hasGesture() && !request.isRedirect)) {
            Navigation.IN_VIEW -> return false
            Navigation.ASK_BROWSER -> Dashboard.parse(url)?.let(external)
            Navigation.BLOCK -> if (request.isRedirect) problem(Problem.REDIRECT) else blocked()
        }
        return true
    }

    // WebView skips shouldOverrideUrlLoading for POST. This callback runs off the UI thread.
    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
        if (!permitted()) {
            view.post { problem(Problem.NETWORK) }
            return WebResourceResponse("text/plain", "UTF-8", ByteArrayInputStream(byteArrayOf()))
        }
        if (returned != null && request.url.toString().startsWith(Authorization.RETURN)) {
            return WebResourceResponse("text/plain", "UTF-8", ByteArrayInputStream(byteArrayOf()))
        }
        if (!request.isForMainFrame && request.url.scheme != "http") return null
        if (home.navigate(request.url.toString(), kiosk, false) == Navigation.IN_VIEW) return null
        if (request.isForMainFrame) view.post { problem(Problem.REDIRECT) }
        return WebResourceResponse("text/plain", "UTF-8", ByteArrayInputStream(byteArrayOf()))
    }

    override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
        if (!permitted()) {
            view.stopLoading()
            problem(Problem.NETWORK)
        } else if (home.navigate(url, kiosk, false) != Navigation.IN_VIEW) {
            view.stopLoading()
            problem(Problem.REDIRECT)
        } else loading(true)
    }

    override fun onPageFinished(view: WebView, url: String) = loading(false)

    // HA also moves between panels with history.pushState, without a page load.
    override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) = routeChanged(url)

    override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) {
        handler.cancel()
        if (error.url == view.url || Dashboard.parse(error.url.orEmpty())?.origin == home.origin) {
            problem(Problem.CERTIFICATE)
        }
    }

    override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
        if (request.isForMainFrame) problem(Problem.network(error.errorCode, offline()))
    }

    override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, error: WebResourceResponse) {
        if (!request.isForMainFrame) return
        val reason = Problem.http(error.statusCode)
        val page = Dashboard.parse(request.url.toString())
        val url = page?.url?.substringBefore('#')
        // Only the requested document can offer recovery, never an auth page or another navigation.
        if (reason == Problem.ADDRESS && missingDashboard != null && kiosk && request.method == "GET" &&
            !request.isRedirect && permitted() && page?.origin == home.origin &&
            !page.path.startsWith("/auth", ignoreCase = true) &&
            (url == home.url.substringBefore('#') || url == home.forFrontend().substringBefore('#'))) {
            missingDashboard.invoke(home)
        } else problem(reason)
    }

    override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
        problem(Problem.WEBVIEW)
        return true
    }
}
