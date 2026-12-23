package com.smartqasa.view.mobile

import com.smartqasa.view.Configuration
import com.smartqasa.view.SettingsStore
import com.smartqasa.view.browser.Problem
import com.smartqasa.view.connection.ConnectionFailure
import com.smartqasa.view.connection.HomeRoutes
import com.smartqasa.view.connection.Session
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import com.smartqasa.view.connection.withDevice
import com.smartqasa.view.connection.ViewError
import com.smartqasa.view.connection.ViewFailure
import org.json.JSONObject
import kotlin.random.Random

internal class DeliveryBackoff(private val initial: Long = 2_000L) {
    private var limit = initial

    fun reset() { limit = initial }

    fun next(): Long {
        val wait = Random.nextLong(limit * 3 / 4, limit + 1)
        limit = (limit * 2).coerceAtMost(60_000L)
        return wait
    }
}

/** One subscription per registration. The legacy dashboard-only path can show plain text only. */
internal fun Configuration.wantsDelivery(inFront: Boolean, service: Boolean, messages: Boolean, find: Boolean) =
    inFront && registered ||
        service && deliveryEnabled && (messages || find)

internal enum class Destination { TEXT, ALERT, CONTROL, CAPTURE }

internal fun Configuration.destination(event: JSONObject, inFront: Boolean, messages: Boolean, find: Boolean): Destination? {
    val message = event.opt("message") as? String ?: return null
    val kind = notice(event, messages, find)
    if (foregroundTextOnly) return Destination.TEXT.takeIf { inFront && kind == Notice.MESSAGE }
    if (!deliveryEnabled) return null
    if (kind != null) return Destination.ALERT
    if (event.opt("kind") != "command" || !inFront || !display.kiosk) return null
    if (message == CaptureRequest.MESSAGE) return Destination.CAPTURE.takeIf { capture }
    return Destination.CONTROL.takeIf { controlsEnabled && message == "view_maintenance" }
}

internal interface DeliveryExtension {
    fun event(event: JSONObject): Boolean
    fun result(id: Int, packet: JSONObject): Boolean
    fun close()
}

internal object Delivery {
    private var extension: DeliveryExtension? = null
    private var location: Pair<Session, PushChannel>? = null
    // A tap may coincide with a foreground/background handoff. Wait briefly for
    // the subscription, but never resend an action after an ambiguous response.
    suspend fun notificationAction(home: Configuration, receipt: String, name: String, reply: String?,
        valid: () -> Boolean): Boolean {
        repeat(20) {
            if (!valid()) return false
            val active = location
            if (connected && active != null && active.first.config.sameDelivery(home)) {
                active.first.checkRoute()
                return active.second.notificationAction(receipt, name, reply)
            }
            delay(100)
        }
        return false
    }
    suspend fun fix(home: Configuration, origin: String, fields: JSONObject, valid: () -> Boolean): Boolean {
        val (session, channel) = location ?: return false
        if (!connected || !session.config.sameDelivery(home) || session.site.origin != origin) return false
        session.checkRoute()
        check(valid())
        channel.fix(fields)
        return true
    }
    fun withdrawApps() {
        extension?.close()
        extension = null
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var worker: Job? = null
    private var foreground: ViewClient? = null
    private var alerts: AlertService? = null
    var connected = false
        private set
    private var rejectedStatusFor: String? = null
    fun statusRejected(home: Configuration) = home.installId != null && home.installId == rejectedStatusFor

    fun attach(client: ViewClient) {
        foreground = client
        restart()
    }

    fun trackingChanged() { foreground?.refreshStatus() }

    fun messagesChanged() {
        if (foreground != null) restart()
    }

    fun detach(client: ViewClient) {
        if (foreground !== client) return
        foreground = null
        restart()
    }

    fun service(service: AlertService?) {
        alerts = service
        restart()
    }

    fun networkChanged(service: AlertService) {
        if (service === alerts && foreground == null) restart()
    }

    private fun restart() {
        withdrawApps()
        worker?.cancel()
        connected = false
        val client = foreground
        val service = alerts
        service?.state(false)
        val routes = client?.routes ?: service?.let { HomeRoutes(it, backgroundLocation = true) } ?: return
        val store = SettingsStore(routes.app)
        val options = AlertOptions(routes.app)
        fun interested(saved: Configuration): Boolean {
            // Interactive commands work without POST_NOTIFICATIONS or a running alert service.
            if (client != null && saved.registered) return true
            return options.permitted() && saved.wantsDelivery(client != null, service != null,
                options.enabled(saved, "messages") || TrackingState(routes.app, saved).remote,
                options.enabled(saved, "find"))
        }
        worker = scope.launch {
            val owner = coroutineContext.job
            val backoff = DeliveryBackoff()
            var localUntil = 0L
            var legacyServer = false
            while (isActive) {
                val saved = store.read() ?: return@launch
                if (!interested(saved)) return@launch
                val network = routes.activeNetwork
                val normal = routes.resolve(saved, push = !saved.foregroundTextOnly)
                val apps = if (client != null && saved.manageApps)
                    saved.appRoute(routes.currentFor(saved.network), legacyServer) else null
                val alternate = apps?.usesHttp == false && normal?.usesHttp == true && saved.localAccess
                val local = alternate && android.os.SystemClock.elapsedRealtime() < localUntil
                val site = if (local) normal else apps ?: normal
                if (network == null || site == null || saved.foregroundTextOnly &&
                    saved.reportRoute(routes.currentFor(saved.network))?.origin != site.origin) {
                    delay(5_000)
                    continue
                }
                // Guard refresh, WebSocket authentication, subscriptions, receipts and late callbacks.
                // Changing the home, network, permissions or worker invalidates an old socket.
                fun current(): Configuration {
                    val live = store.read()
                    if (!owner.isActive || live == null || !saved.sameDelivery(live) ||
                        network != routes.activeNetwork || !interested(live) ||
                        live.foregroundTextOnly && live.reportRoute(routes.currentFor(live.network))?.origin != site.origin) throw ConnectionFailure(Problem.NETWORK)
                    return live
                }
                fun permissions() = DevicePermissions.read(routes.app, current(), client != null, service != null)
                val session = Session.forDelivery(routes, saved, site, legacyServer) { current() }
                try {
                    session.withDevice(routes.app, subscribe = true, permissions = ::permissions) { protocol ->
                        // An older integration can manage apps only over HTTPS. Reopen once on the
                        // paired route, never in response to a key mismatch or rejected LAN request.
                        if (apps?.usesHttp == true && saved.secureHome && protocol.offered("managed_apks") &&
                            !protocol.offered("managed_apps_lan_v1")) {
                            legacyServer = true
                            return@withDevice
                        }
                        val push = PushChannel(protocol, eligible = {
                            session.checkRoute()
                            client?.eligible(current()) == true
                        }, refresh = { client?.refreshStatus() }, reportResult = { accepted ->
                            session.checkRoute()
                            if (accepted) backoff.reset()
                            if (client != null) rejectedStatusFor = if (accepted) null else saved.installId
                        })
                        push.zoneUpdate = { result ->
                            session.checkRoute()
                            TrackingState(routes.app, current()).syncZones(result)
                        }
                        session.checkRoute()
                        connected = saved.deliveryEnabled
                        if (connected) service?.state(true)
                        coroutineScope {
                            val packages = if (client != null && apps != null && !local)
                                com.smartqasa.view.apps.AppDelivery.attach(this, routes.app, protocol, session, ::current, client::interactive)
                            else null
                            extension = packages
                            push.extension = packages
                            location = session to push
                            val reports = launch {
                                if (client != null) client.report(session, push, ::current, ::permissions)
                                else if (push.supportsPermissions) push.backgroundPermissions(routes.app, ::current)
                            }
                            // Also close an idle subscription if Android stops exposing the SSID.
                            val watch = launch {
                                val stable = android.os.SystemClock.elapsedRealtime() + 60_000L
                                while (isActive) {
                                    delay(10_000)
                                    if (local && android.os.SystemClock.elapsedRealtime() >= localUntil)
                                        throw ConnectionFailure(Problem.NETWORK)
                                    session.checkRoute()
                                    if (android.os.SystemClock.elapsedRealtime() >= stable) backoff.reset()
                                }
                            }
                            try {
                                while (isActive) {
                                    val event = push.nextConfirmed()
                                    session.checkRoute()
                                    val live = current()
                                    if (event.opt("kind") == "notification" && event.has("data")) {
                                        val status = HomeNotifications.receive(routes.app, live, event)
                                        push.notificationStatus(event.getString("hass_confirm_id"), status)
                                        continue
                                    }
                                    if (event.opt("kind") == "command" && event.optString("message") == "view_location") {
                                        Tracking.command(routes.app, live, event, client != null)
                                        continue
                                    }
                                    if (ProtectionCommand.matches(event)) {
                                        try {
                                            if (client != null && push.authorized(event))
                                                client.protect(event, live, session, push)
                                        } finally {
                                            push.finished()
                                        }
                                        continue
                                    }
                                    val notify = options.permitted()
                                    when (live.destination(event, client != null,
                                        notify && options.enabled(live, "messages"),
                                        notify && options.enabled(live, "find"))) {
                                        Destination.TEXT -> options.localMessage(live, event)
                                        Destination.ALERT -> service?.receive(live, event)
                                        Destination.CONTROL -> if (!push.supportsPermissions || live.reports)
                                            client?.handle(event, live, session, push.supportsPermissions)
                                        Destination.CAPTURE -> client?.capture(event, live, session, push)
                                        null -> Unit
                                    }
                                }
                            } finally {
                                if (location?.second === push) location = null
                                push.disconnected()
                                packages?.close()
                                if (extension === packages) extension = null
                                reports.cancel()
                                watch.cancel()
                            }
                        }
                    }
                } catch (_: BackgroundPermissions.Resubscribe) {
                    // The old socket is closed. Re-read current grants and authenticate from scratch.
                    continue
                } catch (e: CancellationException) {
                    if (!isActive) throw e
                } catch (e: ViewFailure) {
                    if (e.reason != ViewError.UNAVAILABLE && e.reason != ViewError.INVALID) return@launch
                } catch (_: Exception) {
                    // A previously approved local connection can carry ordinary controls only.
                    if (alternate && !local) localUntil = android.os.SystemClock.elapsedRealtime() + 120_000
                } finally {
                    if (isActive) {
                        connected = false
                        service?.state(false)
                    }
                }
                delay(backoff.next())
            }
        }
    }
}
