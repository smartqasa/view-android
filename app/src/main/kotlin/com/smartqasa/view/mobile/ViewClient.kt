package com.smartqasa.view.mobile

import android.content.Context
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.edit
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.Lifecycle
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.smartqasa.view.Configuration
import com.smartqasa.view.kiosk.inControls
import com.smartqasa.view.SettingsStore
import com.smartqasa.view.R
import com.smartqasa.view.connection.HomeRoutes
import com.smartqasa.view.connection.Session
import com.smartqasa.view.connection.withDevice
import com.smartqasa.view.connection.ViewFailure
import com.smartqasa.view.connection.ViewError
import kotlinx.coroutines.channels.Channel
import com.smartqasa.view.core.Dashboard
import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/** Foreground only. New sessions cancel the old subscription and pending updates. */
internal class ViewClient(
    private val activity: AppCompatActivity,
    val routes: HomeRoutes,
    private val execute: (Request, Dashboard) -> Outcome,
    private val dashboard: DashboardCapture,
    private val displayState: () -> String,
) {
    private val device = ManagedDevice(activity)
    private val prefs = activity.getSharedPreferences("maintenance", Context.MODE_PRIVATE)
    private val gate = Gate(prefs)
    private var updates: Job? = null
    private var location: Job? = null
    private val connected get() = Delivery.connected

    private val refresh = Channel<Unit>(Channel.CONFLATED)
    fun refreshStatus() { refresh.trySend(Unit) }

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
        updates = activity.lifecycleScope.launch(Dispatchers.IO) {
            val reporting = currentCoroutineContext().job
            val store = SettingsStore(activity)
            var previous: Status? = null
            var next = 0L
            var retry = 2_000L
            while (isActive) {
                val current = store.read() ?: break
                if (!saved.sameDelivery(current)) break
                val sample = if (current.reports) Status.read(activity, current, displayState()) else null
                val now = android.os.SystemClock.elapsedRealtime()
                val site = current.reportRoute(routes.currentFor(current.network))
                val network = routes.activeNetwork
                var wait = if (current.remoteUpdates || current.overnight) 3_000L else 15_000L
                if (site != null && network != null && (sample != previous || now >= next)) {
                    try {
                        val report = Session.guarded(current, site) {
                            val live = store.read()
                            check(reporting.isActive && network == routes.activeNetwork && live != null &&
                                current.sameDelivery(live) && live.reports == current.reports &&
                                live.shareLocation == current.shareLocation && live.commands == current.commands &&
                                live.remoteDisplay == current.remoteDisplay && live.remoteAudio == current.remoteAudio &&
                                live.remoteUpdates == current.remoteUpdates &&
                                live.reportRoute(routes.currentFor(live.network))?.origin == site.origin)
                            routes.check(current, site)
                        }
                        report.withDevice(routes.app) { protocol ->
                            val fields = JSONObject().put("status", sample?.fields() ?: JSONObject.NULL)
                            if (!current.shareLocation || !LocationSharing.permitted(activity))
                                fields.put("location", JSONObject.NULL)
                            protocol.report(fields)
                        }
                        previous = sample
                        next = if (sample == null) Long.MAX_VALUE else now + 240_000
                        retry = 2_000L
                    } catch (e: CancellationException) {
                        if (!isActive) throw e
                        next = 0
                    } catch (e: Exception) {
                        if (e is ViewFailure && e.reason in setOf(ViewError.REVOKED, ViewError.AUTHORIZATION,
                                ViewError.MISSING, ViewError.REPLACED)) break
                        next = 0
                        wait = retry
                        retry = (retry * 2).coerceAtMost(60_000L)
                    }
                }
                if (withTimeoutOrNull(wait) { refresh.receive() } != null) next = 0
            }
        }
        AlertService.sync(activity, saved)
        Delivery.attach(this)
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

    suspend fun handle(event: JSONObject, saved: Configuration, session: Session) {
        val request = withContext(Dispatchers.IO) { gate.accept(event, Instant.now().epochSecond, saved) } ?: return
        session.checkRoute()
        val source = session.site
        val latest = SettingsStore(activity).read() ?: return
        if (!saved.sameDelivery(latest) || !request.allowed(latest) || !latest.controlsEnabled ||
            routes.resolve(latest, push = true)?.origin != source.origin) return
        if (!activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) ||
            !activity.hasWindowFocus() || !connected) {
            remember(request.command, Outcome.BUSY)
            return
        }
        val status = runCatching { execute(request, source) }.getOrDefault(Outcome.FAILED)
        remember(request.command, status)
        refreshStatus()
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
            if (!device.canReboot()) add(activity.getString(R.string.reboot_no))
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
        Delivery.detach(this)
        location?.cancel()
        location = null
        updates?.cancel()
        updates = null
    }
}
