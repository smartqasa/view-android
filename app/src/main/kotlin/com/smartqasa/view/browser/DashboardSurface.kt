package com.smartqasa.view.browser

import android.os.SystemClock
import android.webkit.WebView
import com.smartqasa.view.core.Dashboard
import kotlin.coroutines.resume
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

/** A dashboard document, independent of View device registration and notification permissions. */
internal class DashboardSurface(
    private val view: WebView,
    private val scope: CoroutineScope,
    private val site: Dashboard,
    private val current: () -> Boolean,
    private val wantsSaver: () -> Boolean,
    private val reveal: (Boolean) -> Unit,
    private val settled: () -> Unit,
    private val ready: () -> Unit,
    private val failed: () -> Unit,
    private val availabilityChanged: () -> Unit = {},
    private val power: DashPower? = null,
) {
    var dashboardVisible = false
        private set(value) {
            if (field == value) return
            field = value
            availabilityChanged()
        }
    private var watch: Job? = null
    private var initialized = false
    private var startedAt: Long? = null
    private var disconnected: Long? = null
    private var requested = false
    private var displayed = false
    private var declined = false
    private var changedAt = 0L
    private var closing = false
    val engaged get() = requested || closing

    fun stop() {
        power?.stop()
        cancelWatch()
    }

    fun powerChanged() { power?.changed() }

    private fun cancelWatch() {
        watch?.cancel()
        watch = null
        if (displayed) reveal(false)
        displayed = false
        disconnected = null
    }

    // Android can resume behind a system dialog before the lifecycle and window are
    // current again. Reattach a stopped watcher without disturbing a live saver.
    fun resume() {
        if (watch?.isActive != true && current()) refresh()
    }

    // Wakes, route changes and page replacements cancel pending script and visual callbacks.
    fun refresh() {
        cancelWatch()
        if (!current()) power?.stop()
        if (!wantsSaver()) declined = false
        watch = scope.launch {
            val start = startedAt ?: now().also { startedAt = it }
            while (isActive && current()) {
                val url = view.url.orEmpty()
                if (Dashboard.parse(url)?.origin != site.origin) {
                    power?.stop()
                    conceal()
                    return@launch
                }
                val result = evaluate(STATUS)
                if (!isActive) return@launch
                if (!current()) {
                    power?.stop()
                    return@launch
                }
                if (view.url != url) {
                    power?.stop()
                    conceal()
                    continue
                }
                val state = stateOf(result)
                val panel = state == READY || state == ACTIVE || state == COMMUNITY
                power?.panel(panel, result?.startsWith("\"+") == true)
                val time = now()
                dashboardVisible = panel || state == OTHER
                val want = wantsSaver()
                val unavailable = state == OFFLINE || state == STARTING && (initialized || time - start > 18_000)
                if (unavailable) {
                    conceal()
                    val since = disconnected ?: time.also { disconnected = it }
                    if (time - since >= 3_000) {
                        failed()
                        return@launch
                    }
                } else if (state != null) {
                    disconnected = null
                    if (!initialized && state != STARTING) {
                        initialized = true
                        ready()
                    }
                }

                if (requested && (!want || state != READY && state != ACTIVE ||
                        !displayed && time - changedAt > 4_000)) {
                    conceal()
                    requested = false
                    closing = true
                    changedAt = time
                    declined = want && !unavailable
                    evaluate(HIDE)
                } else if (closing) {
                    if ((state == READY || state == OTHER || state == COMMUNITY) && drawn() && current() && view.url == url) {
                        closing = false
                        settled()
                    } else if (time - changedAt > 3_000) {
                        // Never pass touches through to a page that failed to dismiss its overlay.
                        failed()
                        return@launch
                    }
                } else if (want && !declined && !requested && state == READY) {
                    changedAt = time
                    requested = true
                    evaluate(SHOW)
                } else if (requested && !displayed && state == ACTIVE && drawn() &&
                    canShow(url) && stateOf(evaluate(STATUS)) == ACTIVE && canShow(url)) {
                    displayed = true
                    reveal(true)
                } else if (displayed && state != ACTIVE) {
                    conceal()
                }
                delay(when {
                    closing || requested && !displayed -> 100L
                    requested || !initialized || disconnected != null -> 500L
                    else -> 2_000L
                })
            }
            if (isActive) power?.stop()
        }
    }

    private fun canShow(url: String) = current() && view.url == url && wantsSaver()

    private fun conceal() {
        if (displayed) reveal(false)
        displayed = false
    }

    private fun now() = SystemClock.elapsedRealtime()

    private suspend fun evaluate(script: String): String? = withTimeoutOrNull(2_000) {
        suspendCancellableCoroutine { reply ->
            view.evaluateJavascript(script) { if (reply.isActive) reply.resume(it) }
        }
    }

    private suspend fun drawn(): Boolean = withTimeoutOrNull(1_000) {
        suspendCancellableCoroutine { reply ->
            view.postVisualStateCallback(0, object : WebView.VisualStateCallback() {
                override fun onComplete(requestId: Long) {
                    if (reply.isActive) reply.resume(true)
                }
            })
        }
    } == true

    internal companion object {
        private const val STARTING = "\"starting\""
        private const val OFFLINE = "\"offline\""
        private const val READY = "\"ready\""
        private const val ACTIVE = "\"active\""
        private const val OTHER = "\"other\""
        private const val COMMUNITY = "\"community\""

        // Existing liveness checks also notice a new panel or cleared snapshot.
        // No extra timer or status request, and no battery values read back.
        private fun stateOf(result: String?) = result?.replaceFirst("\"+", "\"")

        // Fixed main-frame expressions. Only a state label leaves the renderer. No native
        // object, URL, registration data, or credentials are provided to dashboard code.
        private const val GUARD = """
            if (window !== window.top ||
                /^\/(auth|api|config|onboarding|profile|admin|developer-tools)(\/|$)/i.test(location.pathname))
                return 'private';
            const host = document.querySelector('home-assistant');
            if (!host) return 'private';
            const hass = host.hass;
            const saver = window.smartqasaDashSaverV1;
        """
        const val STATUS = """(() => {
            $GUARD
            if (hass?.connected === false || hass?.connection?.connected === false) return 'offline';
            if (!hass?.user) return host.shadowRoot?.querySelector('ha-authorize,ha-auth-flow') ? 'private' : 'starting';
            try {
                const s = saver?.status?.();
                if (s?.version === 1 && typeof s.connected === 'boolean') {
                    if (!s.connected) return 'offline';
                    const panel = s.supported === true && typeof s.active === 'boolean' && typeof saver.setActive === 'function'
                        ? (s.active ? 'active' : 'ready') : 'community';
                    return (window.smartqasaViewPowerV1 == null ? '' : '+') + panel;
                }
            } catch (_) {}
            return 'other';
        })()"""
        const val SHOW = """(() => {
            $GUARD
            if (!hass?.user || !hass.connected || document.visibilityState !== 'visible') return;
            try {
                const s = saver.status();
                if (s?.version === 1 && s.connected === true && s.supported === true && s.active === false)
                    saver.setActive(true);
            } catch (_) {}
        })()"""
        const val HIDE = """(() => {
            $GUARD
            try { if (hass?.user && saver?.status?.()?.version === 1) saver.setActive(false); } catch (_) {}
        })()"""
    }
}
