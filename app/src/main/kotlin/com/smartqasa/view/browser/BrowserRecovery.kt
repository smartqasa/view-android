package com.smartqasa.view.browser

import android.os.Build
import android.os.Handler
import android.os.Looper
import android.webkit.WebView

/** Only transient failures are retried. The delay is reset after a minute of responsive use. */
internal class RetryDelay {
    private var failures = 0
    fun next(problem: Problem): Long? {
        if (problem !in setOf(Problem.SERVER, Problem.WEBVIEW, Problem.OFFLINE)) return null
        val seconds = minOf(300L, 10L shl failures)
        failures = minOf(5, failures + 1)
        return seconds * 1000
    }
    fun stable() { failures = 0 }
}

internal class BrowserRecovery(
    private val active: () -> Boolean,
    private val watchRenderer: () -> Boolean,
    private val retry: () -> Unit,
    private val failed: () -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    private val delay = RetryDelay()
    private var generation = 0
    fun stop() { generation++; main.removeCallbacksAndMessages(null) }

    fun error(problem: Problem) {
        stop()
        if (!active() || problem == Problem.WEBVIEW && !watchRenderer()) return
        val wait = delay.next(problem) ?: return
        main.postDelayed({ if (active()) retry() }, wait)
    }

    fun watch(view: WebView) {
        stop()
        if (!active()) return
        if (!watchRenderer()) {
            main.postDelayed({ delay.stable() }, 60_000)
            return
        }
        val ticket = generation
        var responses = 0
        val stalled = Runnable {
            if (ticket != generation || !active()) return@Runnable
            if (Build.VERSION.SDK_INT >= 29) runCatching { view.webViewRenderProcess?.terminate() }
            failed()
        }
        val probe = object : Runnable {
            override fun run() {
                if (ticket != generation || !active()) return
                main.postDelayed(stalled, 60_000)
                // A constant expression checks responsiveness without inspecting the page or any credentials.
                view.evaluateJavascript("1") {
                    if (ticket != generation || !active()) return@evaluateJavascript
                    main.removeCallbacks(stalled)
                    if (++responses >= 4) delay.stable()
                    main.postDelayed(this, 15_000)
                }
            }
        }
        main.postDelayed(probe, 15_000)
    }
}
