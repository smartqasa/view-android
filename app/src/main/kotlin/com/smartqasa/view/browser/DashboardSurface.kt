package com.smartqasa.view.browser

import android.os.SystemClock
import android.webkit.WebView
import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.core.Motion
import com.smartqasa.view.kiosk.PortalBrightness
import com.smartqasa.view.kiosk.PortalClock
import com.smartqasa.view.kiosk.PortalVolume
import com.smartqasa.view.kiosk.Levels
import com.smartqasa.view.mobile.CameraPopup
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException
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
    private val power: PortalPower? = null,
    private val motionAllowed: () -> Boolean = { false },
    private val monitor: (Motion.Sensitivity?, () -> Unit) -> Unit = { _, _ -> },
    private val overlayChanged: () -> Unit = {},
    private val dashboardAllowed: () -> Boolean = { false },
    private val brightness: (PortalBrightness?, Boolean) -> Unit = { _, _ -> },
    private val audioAllowed: () -> Boolean = { false },
    private val clockPlayer: PortalClock? = null,
    private val cameraDisplayed: (CameraPopup) -> Unit = {},
    private val cameraChime: () -> Unit = {},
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
    private var clockGeneration = 0L
    private var pendingClock: String? = null
    private var activeClock: String? = null
    private var clockUrl: String? = null
    private var cameraWakeUntil = 0L

    fun stop() {
        cancelWatch()
        clearPanel()
    }

    private fun clearPanel() {
        stopClock()
        power?.stop()
        brightness(null, false)
        engaged = false
    }

    fun powerChanged() { power?.changed() }

    fun volume(action: PortalVolume, levels: Levels, reply: (JSONObject?) -> Unit) {
        verifyAudio(clock = false, waitForWake = action == PortalVolume.Read) { allowed ->
            reply(if (allowed) PortalVolume.execute(action, levels) else null)
        }
    }

    /** Stops are token-scoped and never wait for a renderer which may be leaving this page. */
    fun clock(action: PortalClock.Action, reply: (Boolean) -> Unit) {
        val player = clockPlayer ?: return reply(false)
        if (action is PortalClock.Stop) {
            if (action.token != pendingClock && action.token != activeClock) return reply(false)
            stopClock(action.token)
            return reply(true)
        }
        if (action !is PortalClock.Play) return reply(false)
        val ticket = ++clockGeneration
        pendingClock = action.token
        clockUrl = view.url
        verifyAudio(clock = true) { allowed ->
            if (ticket != clockGeneration) return@verifyAudio reply(false)
            pendingClock = null
            if (!allowed || !player.play(action.token, action.kind, action.volume)) {
                stopClock()
                return@verifyAudio reply(false)
            }
            activeClock = action.token
            reply(true)
        }
    }

    private fun stopClock(token: String? = null) {
        if (token == null || pendingClock == token) {
            clockGeneration++
            pendingClock = null
        }
        if (activeClock != null && (token == null || activeClock == token)) {
            clockPlayer?.stop(token)
            activeClock = null
        }
        if (pendingClock == null && activeClock == null) clockUrl = null
    }

    fun routeChanged(url: String) {
        if (clockUrl != null && url != clockUrl) stopClock()
    }

    private fun verifyAudio(clock: Boolean, waitForWake: Boolean = false, reply: (Boolean) -> Unit) {
        val url = view.url
        val document = watch
        fun currentPanel() = document?.isActive == true && document === watch && current() &&
            view.url == url && PortalPower.onPortal(site, url) && audioAllowed()
        fun allowed() = (clock || !engaged) && currentPanel()
        if (!currentPanel()) return reply(false)
        scope.launch {
            // Portal requests Media synchronously as it dismisses its saver. Wait for
            // the next observed state on that page. Never defer or replay a write.
            val until = cameraWakeUntil
            if (waitForWake && engaged && until > now()) {
                while (engaged && now() < until && cameraWakeUntil == until && currentPanel()) delay(50)
            }
            if (!allowed()) return@launch reply(false)
            val visible = try {
                evaluate(audioProof(site.origin, clock)) == "true"
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: RuntimeException) {
                false
            }
            reply(visible && allowed())
        }
    }

    /** An authorized display request is independent of motion detection and camera consent. */
    fun requestDashboard() {
        if (!current() || !PortalPower.onPortal(site, view.url) || !dashboardAllowed()) return
        view.evaluateJavascript(dashboardEvent(site.origin), null)
        refresh()
    }

    private fun portalReady() = watch?.isActive == true && dashboardVisible && current() &&
        PortalPower.onPortal(site, view.url) && dashboardAllowed()

    fun talkReady() = !engaged && portalReady()

    fun cameraReady(request: CameraPopup) = request.fresh() && (request.wake || !engaged) && portalReady()

    fun showCamera(request: CameraPopup) {
        if (!cameraReady(request)) return
        cameraWakeUntil = if (request.wake && engaged) now() + 1_000L else 0L
        val document = watch
        val url = view.url
        // A main-frame navigation can overtake the native checks. Revalidate in the renderer too.
        val script = "location.origin === " + JSONObject.quote(site.origin) +
            " && window.__viewPortalCameraPopup?.(" + request.detail() + "," + request.issued + ")"
        view.evaluateJavascript(script) { shown ->
            val opened = shown == "\"opened\""
            if ((!opened && shown != "true") || watch !== document || url != view.url || !cameraReady(request))
                return@evaluateJavascript
            cameraDisplayed(request)
            if (opened) cameraChime()
        }
    }

    private fun cancelWatch() {
        cameraWakeUntil = 0L
        watch?.cancel()
        watch = null
        stopMotion()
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

    private fun trusted(url: String) = current() && view.url == url && PortalPower.onPortal(site, url) && motionAllowed()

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
                    // Dispatch one local event. Portal decides how to respond.
                    view.evaluateJavascript(event(site.origin, sensitivity), null)
                }
            }
        }
    }

    fun refresh() {
        cancelWatch()
        if (!current()) {
            clearPanel()
            return
        }
        if (!PortalPower.onPortal(site, view.url)) clearPanel()
        watch = scope.launch {
            val start = startedAt ?: now().also { startedAt = it }
            while (isActive && current()) {
                val url = view.url.orEmpty()
                if (Dashboard.parse(url)?.origin != site.origin) {
                    stopMotion()
                    clearPanel()
                    return@launch
                }
                val ticket = generation
                val result = evaluate(STATUS)
                if (!isActive) return@launch
                if (!current()) {
                    stopMotion()
                    clearPanel()
                    return@launch
                }
                if (view.url != url) {
                    stopMotion()
                    clearPanel()
                    continue
                }
                val data = if (result?.startsWith("{") == true && result.length <= 4096)
                    runCatching { JSONObject(result) }.getOrNull() else null
                val label = data?.opt("state") as? String ?: result?.removeSurrounding("\"")
                val state = label?.removePrefix("+")
                val sensitivity = Motion.Sensitivity.entries.firstOrNull { state == it.name.lowercase() }
                // Removing View's blank cover or sending the event does not prove Portal
                // has dismissed its overlay. Wait for the renderer on this same page.
                val onPortal = PortalPower.onPortal(site, url)
                val active = (state == "active" || sensitivity != null) && onPortal
                val panel = state == "ready" || active || state == "community"
                if (clockUrl != null && (!panel || !onPortal || clockUrl != url || !audioAllowed())) stopClock()
                if (panel || !onPortal) engaged = active
                power?.panel(panel, label?.startsWith("+") == true)
                brightness(if (onPortal && panel && data != null) PortalBrightness.read(data) else null, active)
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
                clearPanel()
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
        private const val PANEL = """(() => {
            if (window !== window.top ||
                /^\/(auth|api|config|onboarding|profile|admin|developer-tools)(\/|$)/i.test(location.pathname))
                return 'private';
            const host = document.querySelector('home-assistant');
            if (!host) return 'private';
            const hass = host.hass;
            if (hass?.connected === false || hass?.connection?.connected === false) return 'offline';
            if (!hass?.user) return host.shadowRoot?.querySelector('ha-authorize,ha-auth-flow') ? 'private' : 'starting';
            if (location.pathname.split('/')[1] !== 'smartqasa-portal') return 'other';
            try {
                const portal = window.smartqasaPortalSaverV1;
                const s = portal?.status?.();
                if (s?.version !== 1 || typeof s.connected !== 'boolean') return 'other';
                if (!s.connected) return 'offline';
                const prefix = window.smartqasaViewPowerV1 == null ? '' : '+';
                if (s.supported !== true || typeof s.active !== 'boolean') return prefix + 'community';
                if (!s.active || document.visibilityState !== 'visible') return prefix + 'ready';
                const app = hass.auth?.external?.config;
                if (hass.connected === true && app?.smartqasaView === true &&
                    app.smartqasaViewKiosk === true && app.smartqasaPortalMotion === true) {
                    try {
                        const level = portal.motionSensitivity?.();
                        if (['low','normal','high'].includes(level)) return prefix + level;
                    } catch (_) {}
                }
                return prefix + 'active';
            } catch (_) {}
            return 'other';
        })()"""

        // Keep the old string response unless Portal opts into a local window override.
        // Share the existing probe with motion, without another timer or JS interface.
        const val STATUS = """(() => {
            const state = $PANEL;
            if (!['ready','community','active','low','normal','high'].includes(state.replace(/^\+/, '')) ||
                document.visibilityState !== 'visible') return state;
            try {
                const hass = document.querySelector('home-assistant')?.hass;
                const app = hass?.auth?.external?.config;
                if (hass?.connected !== true || hass.connection?.connected !== true ||
                    app?.smartqasaView !== true || app.smartqasaViewKiosk !== true ||
                    app.smartqasaPortalBrightness !== true) return state;
                const value = window.smartqasaPortalSaverV1?.brightness?.();
                if (!value) return state;
                const {phase, level, saver} = value;
                const valid = n => n === null || (Number.isInteger(n) && n >= 0 && n <= 100);
                if (typeof phase === 'string' && phase.length <= 512 && valid(level) && valid(saver))
                    return {state, phase, level, saver};
            } catch (_) {}
            return state;
        })()"""

        fun audioProof(origin: String, clock: Boolean) = """(() => {
            if (location.origin !== ${JSONObject.quote(origin)} || document.visibilityState !== 'visible' ||
                !['ready','community'${if (clock) ",'active','low','normal','high'" else ""}]
                    .includes(($PANEL).replace(/^\+/, ''))) return false;
            const hass = document.querySelector('home-assistant')?.hass;
            const app = hass?.auth?.external?.config;
            return hass?.connected === true && hass.connection?.connected === true &&
                app?.smartqasaView === true && app.smartqasaViewKiosk === true &&
                app.${if (clock) "smartqasaPortalClock" else "smartqasaPortalVolume"} === true;
        })()"""

        fun event(origin: String, sensitivity: Motion.Sensitivity) = """(() => {
            if (location.origin !== ${JSONObject.quote(origin)}) return;
            if (($PANEL).replace(/^\+/, '') === '${sensitivity.name.lowercase()}')
                window.dispatchEvent(new Event('smartqasa-view-motion-v1'));
        })()"""

        fun dashboardEvent(origin: String) = """(() => {
            if (window !== window.top || location.origin !== ${JSONObject.quote(origin)} ||
                location.pathname.split('/')[1] !== 'smartqasa-portal' ||
                document.visibilityState !== 'visible') return;
            const hass = document.querySelector('home-assistant')?.hass;
            const app = hass?.auth?.external?.config;
            if (!hass?.user || hass.connected !== true || hass.connection?.connected !== true ||
                app?.smartqasaView !== true || app.smartqasaViewKiosk !== true ||
                app.smartqasaPortalMotion !== true) return;
            try {
                const state = window.smartqasaPortalSaverV1?.status?.();
                if (state?.version === 1 && state.connected === true)
                    window.dispatchEvent(new Event('smartqasa-view-dashboard-v1'));
            } catch (_) {}
        })()"""
    }
}
