package com.smartqasa.view.kiosk

import android.annotation.SuppressLint
import android.graphics.Color
import android.view.View
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import com.smartqasa.view.connection.Session
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import okhttp3.Request

private const val BASE = "https://view-saver.invalid"
private const val INDEX = "/local/smartqasa/screensaver/index.html"
private const val SCRIPT = "/local/smartqasa/screensaver/logic.js"
private const val WEATHER = "/local/smartqasa/custom/weather.json"
private const val DEDICATION = "/local/smartqasa/custom/dedication.json"
private const val LIMIT = 256 * 1024L

// Scope narrow-screen typography to Suite's clock. Its normal 2.5rem date can
// strand the day on a line by itself. Leave the site's tablet layout untouched.
private const val CLOCK_READY = """
    (() => {
        const date = document.getElementById('date');
        if (!date?.textContent || !document.getElementById('time')?.textContent) return false;
        if (date.matches('.host > #container.container > #element.element > #date.date')) {
            const style = document.createElement('style');
            style.textContent = '@media (max-width: 600px) { #element.element > #date.date {' +
                'font-size: min(2.5rem, 6.4vw); text-align: center; text-wrap: balance; } }';
            document.head.appendChild(style);
        }
        return true;
    })()
"""

/** Only public Suite assets on the active home. No dashboard cookies, storage, bridges or credentials. */
internal class EssentialsScreen(private val layer: FrameLayout, private val session: Session) : WebViewClient() {
    private var page: WebView? = null
    @Volatile private var closed = false
    private val timeout = Runnable { close() }
    private val client = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .callTimeout(4, TimeUnit.SECONDS).build()

    @SuppressLint("SetJavaScriptEnabled") // The home supplies its clock script. All resource reads go through the list below.
    fun start() {
        val view = WebView(layer.context)
        page = view
        view.setBackgroundColor(Color.BLACK)
        view.alpha = 0f
        view.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        view.isFocusable = false
        with(view.settings) {
            blockNetworkLoads = true
            allowFileAccess = false
            allowContentAccess = false
            javaScriptEnabled = true
            setGeolocationEnabled(false)
        }
        view.webViewClient = this
        layer.addView(view, -1, -1)
        layer.postDelayed(timeout, 8_000)
        view.loadUrl(BASE + INDEX)
    }

    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true

    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
        fun unavailable() = WebResourceResponse("text/plain", "UTF-8", 404, "Unavailable", emptyMap(), null)
        if (closed || request.method != "GET") return unavailable()
        val url = request.url.toString()
        // Essentials requests an optional third-party weather icon. Supply a local symbol
        // so the weather text remains available without directing users to an external CDN.
        if (url.startsWith("https://cdn.jsdelivr.net/npm/@mdi/svg/svg/weather-") && url.endsWith(".svg")) {
            val symbol = when (url.substringAfterLast("/")) {
                "weather-sunny.svg" -> "☀"
                "weather-snowy.svg" -> "❄"
                "weather-rainy.svg", "weather-pouring.svg" -> "☂"
                "weather-lightning.svg", "weather-lightning-rainy.svg" -> "ϟ"
                else -> "☁"
            }
            val icon = """<svg viewBox="0 0 32 32"><text x="16" y="26" text-anchor="middle" font-size="28">$symbol</text></svg>"""
            return WebResourceResponse("image/svg+xml", "UTF-8", 200, "OK",
                mapOf("Access-Control-Allow-Origin" to BASE), icon.byteInputStream())
        }
        val type = when (url) {
            BASE + INDEX -> "text/html"
            BASE + SCRIPT -> "text/javascript"
            BASE + WEATHER, BASE + DEDICATION -> "application/json"
            else -> return unavailable()
        }
        return runCatching {
            session.checkRoute()
            val call = client.newCall(Request.Builder().url(session.site.origin + url.removePrefix(BASE)).build())
            call.execute().use { response ->
                val source = response.body.source()
                if (!response.isSuccessful || source.request(LIMIT + 1) || closed) return unavailable()
                val bytes = source.readByteArray()
                session.checkRoute()
                val headers = mapOf("Cache-Control" to "no-store", "Content-Security-Policy" to
                    "default-src 'none'; style-src 'unsafe-inline'; script-src 'self'; " +
                    "connect-src 'self' https://cdn.jsdelivr.net; base-uri 'none'; form-action 'none'")
                WebResourceResponse(type, "UTF-8", 200, "OK", headers, bytes.inputStream())
            }
        }.getOrElse { unavailable() }
    }

    override fun onPageFinished(view: WebView, url: String) {
        if (url != BASE + INDEX || closed) return
        fun ready() {
            if (closed) return
            view.evaluateJavascript(CLOCK_READY) {
                if (!closed) {
                    if (it == "true") {
                        layer.removeCallbacks(timeout)
                        view.alpha = 1f
                    } else view.postDelayed(::ready, 250)
                }
            }
        }
        ready()
    }

    override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
        close()
        return true
    }

    fun close() {
        closed = true
        client.dispatcher.cancelAll()
        layer.removeCallbacks(timeout)
        page?.let { layer.removeView(it); it.destroy() }
        page = null
    }
}
