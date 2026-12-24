package com.smartqasa.view.mobile

import android.content.Context
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.edit
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.Lifecycle
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.smartqasa.view.Configuration
import com.smartqasa.view.PhoneSession
import com.smartqasa.view.kiosk.inControls
import com.smartqasa.view.SettingsStore
import com.smartqasa.view.R
import com.smartqasa.view.browser.DashboardSurface
import com.smartqasa.view.connection.HomeRoutes
import com.smartqasa.view.connection.Session
import com.smartqasa.view.kiosk.KioskLock
import com.smartqasa.view.core.Dashboard
import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/** Foreground only. New sessions cancel the old subscription and pending updates. */
internal class ViewClient(
    private val activity: AppCompatActivity,
    val routes: HomeRoutes,
    private val execute: (Request, Dashboard) -> Outcome,
    private val commandFocused: (Command) -> Boolean,
    private val dashboard: DashboardCapture,
    private val protection: () -> KioskLock,
    private val dashboardBrightness: () -> Int,
    private val displayState: () -> String,
    private val portal: () -> DashboardSurface? = { null },
) {
    private val prefs = activity.getSharedPreferences("maintenance", Context.MODE_PRIVATE)
    private val gate = Gate(prefs)
    private var location: Job? = null
    private val connected get() = Delivery.connected

    private var refresh: SensorSignals? = null
    fun refreshStatus() { refresh?.request() }
    private var activeSensors: PhoneSession? = null
    private var sensorGeneration = 0L

    fun invalidateSensors() {
        sensorGeneration++
        activeSensors?.close()
    }

    fun start(session: Session) {
        stop()
        val saved = session.config
        if (saved.installId == null || saved.credential.isNullOrEmpty()) {
            AlertService.sync(activity, saved)
            return
        }
        if (LocationSharing.enabled(saved)) location = activity.lifecycleScope.launch(Dispatchers.IO) {
            while (isActive) {
                LocationSharing.report(routes, saved, inBackground = false)
                delay(LocationSharing.INTERVAL)
            }
        }
        AlertService.sync(activity, saved)
        Delivery.attach(this)
    }

    fun interactive() = activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
        activity.hasWindowFocus() && !activity.isInMultiWindowMode && !activity.isInPictureInPictureMode

    fun eligible(home: Configuration) = home.remoteProtection && home.deliveryEnabled && connected &&
        activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
        activity.hasWindowFocus() && protection().remoteReady

    suspend fun protect(event: JSONObject, home: Configuration, session: Session, push: PushChannel) {
        val action = ProtectionCommand.parse(event) ?: return
        if (!eligible(home) || !withContext(Dispatchers.IO) { action.consume(prefs) }) return
        session.checkRoute()
        if (!action.valid() || !push.authorized(event)) return
        protection().set(action.value == 1)
    }

    /** Only this foreground subscription writes status. Location uses its own partial report. */
    suspend fun report(session: Session, push: PushChannel, current: () -> Configuration,
        permissions: () -> DevicePermissions) {
        val sensors = if (push.supportsPhoneSensors && !com.smartqasa.view.Product.kiosk)
            PhoneSession(activity) else null
        activeSensors = sensors
        refresh = push.sensors
        try {
            sendStatus(session, push, current, permissions, sensors)
        } finally {
            if (activeSensors === sensors) activeSensors = null
            if (refresh === push.sensors) refresh = null
            sensors?.close()
        }
    }

    private suspend fun sendStatus(session: Session, push: PushChannel, current: () -> Configuration,
        permissions: () -> DevicePermissions, sensors: PhoneSession?) {
        var previous: Status? = null
        var lastGrants: DevicePermissions? = null
        var lastTracking: String? = null
        var next = 0L
        var sampledAt: Long? = null
        var pending: String? = null
        val invalidReport = DeliveryBackoff(10_000L)
        while (currentCoroutineContext().isActive) {
            val home = current()
            val generation = sensorGeneration
            val content = displayState()
            val brightness = dashboardBrightness()
            val plan = SensorPlan.read(activity, home)
            val start = android.os.SystemClock.elapsedRealtime()
            val negotiated = push.supportsSensorUpdates
            if (negotiated && home.reports && !push.changing) {
                val requested = push.sensors.take(start)
                if (pending != "manual") pending = requested ?: pending
                if (pending == null) pending = when {
                    sampledAt == null -> "startup"
                    start - sampledAt >= plan.frequency.interval(previous?.charging == true) -> "periodic"
                    else -> null
                }
            }
            // Keep display, update progress and permissions responsive without resampling
            // the full phone sensor list every time an administrative value changes.
            val collectPhone = push.supportsPhoneSensors && (!negotiated || pending != null)
            var sample = if (home.reports) withContext(Dispatchers.IO) {
                Status.read(activity, home, content, collectPhone, brightness)
            } else null
            if (generation != sensorGeneration) continue
            if (sensors != null) {
                val base = sample?.phoneSensors
                if (sample != null && base != null) {
                    sample = sample.copy(phoneSensors = base +
                        sensors.read(home, secure = !session.site.usesHttp))
                } else if (sample == null) sensors.close()
            }
            session.checkRoute()
            val live = current()
            // A setting can change while a status report is being sampled on IO.
            if (generation != sensorGeneration || !home.sameDelivery(live) || home.display != live.display ||
                plan != SensorPlan.read(activity, live) ||
                home.remoteDisplay && (content != displayState() || brightness != dashboardBrightness()) ||
                home.overnight != live.overnight || home.beta != live.beta ||
                home.reports != live.reports || home.phoneSensors != live.phoneSensors ||
                home.commands != live.commands ||
                home.remoteAudio != live.remoteAudio || home.remoteDisplay != live.remoteDisplay ||
                home.remoteReboot != live.remoteReboot || home.remoteUpdates != live.remoteUpdates || home.shareLocation != live.shareLocation) continue
            if (sample != null && push.supportsProtection && home.display.kiosk && protection().owned)
                sample = sample.copy(protection = protection().active, remoteProtection = eligible(live))
            val grants = if (push.supportsPermissions) permissions() else null
            val now = android.os.SystemClock.elapsedRealtime()
            // HA treats the first complete status after confirmation as the result. Never
            // send an unrelated sample while that command is being confirmed or applied.
            val tracking = TrackingState(activity, live)
            val config = tracking.snapshot()
            val status = if (negotiated) sample?.copy(phoneSensors = null) else sample
            if (!push.changing && (pending != null || status != previous || lastGrants != grants ||
                    lastTracking != config.toString() || now >= next)) {
                val fields = JSONObject().put("status", sample?.fields() ?: JSONObject.NULL)
                if (negotiated) {
                    fields.put(SensorPlan.KEY, plan.fields(pending))
                    val phone = fields.optJSONObject("status")?.optJSONObject("phone_sensors")
                    if (pending != null && phone?.has(SensorPlan.PHONE_TRIGGER) == true)
                        phone.put(SensorPlan.PHONE_TRIGGER, pending)
                }
                fields.put("location_v1", config)
                if (!tracking.authorized)
                    fields.put("location", JSONObject.NULL)
                if (grants != null) fields.put("permissions", grants.fields())
                if (push.supportsConnectionDiagnostics) ConnectionPolicy.attach(activity, live, session.site, fields)
                val sent = if (sample != null && pending != null)
                    ConnectionPolicy.sample(activity, live) { push.report(fields) }
                else push.report(fields)
                if (!sent) {
                    next = 0L
                    delay(invalidReport.next())
                    continue
                }
                invalidReport.reset()
                if (sample != null && pending != null) {
                    sampledAt = now
                    SensorScheduler.recorded(live, now)
                }
                pending = null
                lastTracking = config.toString()
                if (sample != null && tracking.regular && tracking.flag("includeSensor") &&
                    (status != previous || now >= next)) {
                    Tracking.scope.launch(Dispatchers.IO) { LocationSharing.single(tracking, false) }
                }
                previous = status
                lastGrants = grants
                next = if (sample == null && grants == null) Long.MAX_VALUE else now + PERMISSION_INTERVAL
            }
            val wait = if (home.remoteUpdates || home.overnight) 3_000L else 15_000L
            if (push.sensors.pause(wait)) next = 0L
        }
    }

    fun cameraReady(request: CameraPopup, home: Configuration) =
        connected && CameraPopup.allowed(home) && portal()?.cameraReady(request) == true

    suspend fun camera(event: JSONObject, saved: Configuration, session: Session) {
        val request = CameraPopup.parse(event) ?: return
        val target = portal() ?: return
        if (!cameraReady(request, saved) || !withContext(Dispatchers.IO) { request.consume(prefs) }) return
        // Recheck the same registration, live screen and local grants after writing the receipt.
        session.checkRoute()
        val live = SettingsStore(activity).read() ?: return
        if (portal() !== target || !saved.sameDelivery(live) || live.dashboard.url != saved.dashboard.url ||
            !live.allowsDelivery(routes.currentFor(live.network), session.site) ||
            !connected || !CameraPopup.allowed(live)) return
        target.showCamera(request)
    }

    suspend fun capture(event: JSONObject, saved: Configuration, session: Session, push: PushChannel) {
        val request = CaptureRequest.parse(event, Instant.now().epochSecond) ?: return
        fun authorized(): Boolean {
            session.checkRoute()
            val live = SettingsStore(activity).read() ?: return false
            return saved.display.kiosk && live.display.kiosk && live.capture &&
                saved.sameDelivery(live) && live.dashboard.url == saved.dashboard.url &&
                request.fresh(Instant.now().epochSecond) && connected
        }
        if (!authorized()) return
        val target = dashboard.visible() ?: return
        val handler = push.claim(request) ?: return
        val image = if (!authorized() || target != dashboard.visible()) null else try {
            withTimeoutOrNull(6_000) { dashboard.render(target, ::authorized) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: RuntimeException) {
            // A disappearing renderer declines this one claim without breaking other commands.
            null
        }
        val pixels = image?.takeIf { authorized() && dashboard.visible() == target }
        push.reply(request, handler, pixels)
        if (pixels != null) dashboard.sent()
    }

    suspend fun handle(event: JSONObject, saved: Configuration, session: Session, negotiated: Boolean) {
        val request = withContext(Dispatchers.IO) { gate.accept(event, Instant.now().epochSecond, saved) } ?: return
        applyRequest(request, saved, session, negotiated)
    }

    suspend fun notificationControl(request: Request, saved: Configuration, session: Session): Outcome {
        if (!saved.reports || !saved.controlsEnabled) return Outcome.DENIED
        val accepted = withContext(Dispatchers.IO) {
            gate.acceptNotification(request, Instant.now().epochSecond, saved)
        } ?: return Outcome.DENIED
        return applyRequest(accepted, saved, session, negotiated = true, notification = true)
    }

    private fun applyRequest(request: Request, saved: Configuration, session: Session,
        negotiated: Boolean, notification: Boolean = false): Outcome {
        session.checkRoute()
        val source = session.site
        val latest = SettingsStore(activity).read() ?: return Outcome.DENIED
        // The gate wrote a replay receipt off the main thread. Recheck the effective
        // permission after that suspension and before acting on this subscription.
        if (negotiated && (!latest.reports || request.command == Command.REBOOT &&
                !DevicePermissions.canReboot(activity, latest))) return Outcome.DENIED
        if (notification && !NotificationCommands.allowed(activity, latest)) return Outcome.DENIED
        if (!saved.sameDelivery(latest) || !request.allowed(latest) || !latest.controlsEnabled ||
            !latest.allowsDelivery(routes.currentFor(latest.network), source)) return Outcome.DENIED
        if (!activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) ||
            !commandFocused(request.command) || !connected) {
            remember(request.command, Outcome.BUSY)
            return Outcome.BUSY
        }
        val status = runCatching { execute(request, source) }.getOrDefault(Outcome.FAILED)
        remember(request.command, status)
        refreshStatus()
        return status
    }

    private fun remember(command: Command, result: Outcome) {
        val message = command.name.lowercase().replace('_', ' ') + " · " + result.name.lowercase()
        prefs.edit { putString("outcome", message) }
    }

    fun settings(saved: Configuration, toggle: (Boolean) -> Unit) {
        val supported = saved.deliveryEnabled
        val message = buildList {
            add(activity.getString(when {
                !supported -> R.string.maintenance_register
                !saved.commands -> R.string.maintenance_off
                connected -> R.string.maintenance_ready
                else -> R.string.maintenance_wait
            }))
            prefs.getString("outcome", null)?.let { add(activity.getString(R.string.last_command, it)) }
        }.joinToString("\n\n")
        val dialog = MaterialAlertDialogBuilder(activity).setTitle(R.string.maintenance)
            .setMessage(message).setNegativeButton(R.string.close, null)
        if (saved.commands) {
            dialog.setPositiveButton(R.string.maintenance_disable) { _, _ -> toggle(false) }
        } else if (supported) {
            dialog.setPositiveButton(R.string.maintenance_enable) { _, _ ->
                MaterialAlertDialogBuilder(activity).setTitle(R.string.maintenance_title)
                    .setMessage(R.string.maintenance_consent).setNegativeButton(R.string.go_back, null)
                    .setPositiveButton(R.string.maintenance_enable) { _, _ -> toggle(true) }.show().inControls(activity)
            }
        }
        dialog.show().inControls(activity)
    }

    fun stop() {
        invalidateSensors()
        Delivery.detach(this)
        location?.cancel()
        location = null
    }
}
