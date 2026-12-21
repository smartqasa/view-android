package com.smartqasa.view.browser

import android.os.SystemClock
import android.webkit.WebView
import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.core.Motion
import kotlin.coroutines.resume
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/** A dashboard document, independent of View device registration and notification permissions. */
internal class DashboardSurface(
    private val view: WebView,
    private val scope: CoroutineScope,
    private val site: Dashboard,
    private val current: () -> Boolean,
    private val ready: () -> Unit,
    private val failed: () -> Unit,
    private val availabilityChanged: () -> Unit = {},
    private val power: DashPower? = null,
    private val motionAllowed: () -> Boolean = { false },
    private val monitor: (Motion.Sensitivity?, () -> Unit) -> Unit = { _, _ -> },
    private val overlayChanged: () -> Unit = {},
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
    @Volatile var engaged = false
        private set(value) {
            if (field == value) return
            field = value
            overlayChanged()
        }
    private var listening: Motion.Sensitivity? = null
    private var listeningUrl: String? = null
    private var generation = 0L

    fun stop() {
        power?.stop()
        cancelWatch()
    }

    fun powerChanged() { power?.changed() }

    private fun cancelWatch() {
        watch?.cancel()
        watch = null
        stopMotion()
        engaged = false
        disconnected = null
    }

    fun resume() {
        if (watch?.isActive != true && current()) refresh()
    }

    // Also invalidate pending JavaScript replies on touches, focus loss and route changes.
    fun stopMotion() {
        generation++
        if (listening == null) return
        listening = null
        listeningUrl = null
        monitor(null) {}
    }

    private fun trusted(url: String) = current() && view.url == url && DashPower.onDash(site, url) && motionAllowed()

    private fun listen(url: String, sensitivity: Motion.Sensitivity?) {
        if (sensitivity == null || !trusted(url)) {
            stopMotion()
            return
        }
        if (listening == sensitivity && listeningUrl == url) return
        stopMotion()
        listening = sensitivity
        listeningUrl = url
        val ticket = generation
        monitor(sensitivity) {
            if (ticket == generation) {
                stopMotion()
                if (trusted(url)) {
                    // Dispatch one local event. Dash decides how to respond.
                    view.evaluateJavascript(event(site.origin, sensitivity), null)
                }
            }
        }
    }

    fun refresh() {
        cancelWatch()
        if (!current()) power?.stop()
        watch = scope.launch {
            val start = startedAt ?: now().also { startedAt = it }
            while (isActive && current()) {
                val url = view.url.orEmpty()
                if (Dashboard.parse(url)?.origin != site.origin) {
                    power?.stop()
                    stopMotion()
                    engaged = false
                    return@launch
                }
                val ticket = generation
                val result = evaluate(STATUS)
                if (!isActive) return@launch
                if (!current()) {
                    stopMotion()
                    engaged = false
                    power?.stop()
                    return@launch
                }
                if (view.url != url) {
                    power?.stop()
                    stopMotion()
                    engaged = false
                    continue
                }
                val state = result?.removeSurrounding("\"")?.removePrefix("+")
                val sensitivity = Motion.Sensitivity.entries.firstOrNull { state == it.name.lowercase() }
                engaged = (state == "active" || sensitivity != null) && DashPower.onDash(site, url)
                val panel = state == "ready" || engaged || state == "community"
                power?.panel(panel, result?.startsWith("\"+") == true)
                if (ticket == generation) listen(url, sensitivity)
                val time = now()
                dashboardVisible = panel || state == "other"
                val unavailable = state == "offline" || state == "starting" && (initialized || time - start > 18_000)
                if (unavailable) {
                    val since = disconnected ?: time.also { disconnected = it }
                    if (time - since >= 3_000) {
                        failed()
                        return@launch
                    }
                } else if (state != null) {
                    disconnected = null
                    if (!initialized && state != "starting") {
                        initialized = true
                        ready()
                    }
                }

                delay(if (engaged || !initialized || disconnected != null) 500L else 2_000L)
            }
            if (isActive) {
                stopMotion()
                engaged = false
                power?.stop()
            }
        }
    }

    private fun now() = SystemClock.elapsedRealtime()

    private suspend fun evaluate(script: String): String? = withTimeoutOrNull(if (engaged) 500L else 2_000L) {
        suspendCancellableCoroutine { reply ->
            view.evaluateJavascript(script) { if (reply.isActive) reply.resume(it) }
        }
    }

    internal companion object {
        // The same read-only probe runs again in the renderer before dispatch. Nothing is
        // sent to the network, and View never creates, schedules or dismisses an overlay.
        const val STATUS = """(() => {
            if (window !== window.top ||
                /^\/(auth|api|config|onboarding|profile|admin|developer-tools)(\/|$)/i.test(location.pathname))
                return 'private';
            const host = document.querySelector('home-assistant');
            if (!host) return 'private';
            const hass = host.hass;
            if (hass?.connected === false || hass?.connection?.connected === false) return 'offline';
            if (!hass?.user) return host.shadowRoot?.querySelector('ha-authorize,ha-auth-flow') ? 'private' : 'starting';
            if (location.pathname.split('/')[1] !== 'smartqasa-dash') return 'other';
            try {
                const dash = window.smartqasaDashSaverV1;
                const s = dash?.status?.();
                if (s?.version !== 1 || typeof s.connected !== 'boolean') return 'other';
                if (!s.connected) return 'offline';
                const prefix = window.smartqasaViewPowerV1 == null ? '' : '+';
                if (s.supported !== true || typeof s.active !== 'boolean') return prefix + 'community';
                if (!s.active || document.visibilityState !== 'visible') return prefix + 'ready';
                const app = hass.auth?.external?.config;
                if (hass.connected === true && app?.smartqasaView === true &&
                    app.smartqasaViewKiosk === true && app.smartqasaDashMotion === true) {
                    try {
                        const level = dash.motionSensitivity?.();
                        if (['low','normal','high'].includes(level)) return prefix + level;
                    } catch (_) {}
                }
                return prefix + 'active';
            } catch (_) {}
            return 'other';
        })()"""

        fun event(origin: String, sensitivity: Motion.Sensitivity) = """(() => {
            if (location.origin !== ${JSONObject.quote(origin)}) return;
            if (($STATUS).replace(/^\+/, '') === '${sensitivity.name.lowercase()}')
                window.dispatchEvent(new Event('smartqasa-view-motion-v1'));
        })()"""
    }
}
