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

/** HA can accept a socket before the View integration registers its commands. */
internal fun Configuration.retryDelivery(reason: ViewError) = registered && when (reason) {
    ViewError.MISSING, ViewError.UNAVAILABLE, ViewError.INVALID -> true
    ViewError.REVOKED, ViewError.AUTHORIZATION, ViewError.REPLACED, ViewError.INVALID_REPORT -> false
}

/** One subscription per registration. The legacy dashboard-only path can show plain text only. */
internal fun Configuration.wantsDelivery(inFront: Boolean, service: Boolean, messages: Boolean, find: Boolean,
    background: Boolean = false) =
    inFront && registered || service && deliveryEnabled && (messages || find || background)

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
    fun activeMethod(home: Configuration): String? {
        val current = location?.first ?: return null
        if (!home.registered || !current.config.sameDelivery(home) ||
            runCatching { current.checkRoute() }.isFailure) return null
        return ConnectionPolicy.method(home, current.site)
    }
    @Volatile private var sensorOwner: String? = null
    private var sensorRoute: Pair<String?, android.net.Network>? = null
    fun hasSensorOwner(home: Configuration) = home.installId != null && sensorOwner == home.installId
    fun sensorSettingsChanged() { location?.second?.sensors?.request("settings") }

    // Never reuse another home's ID or let a dashboard supply a device for Assist.
    fun assistDevice(assist: Session): String? {
        val (session, channel) = location ?: return null
        if (!connected || foreground == null || !session.config.sameDelivery(assist.config)) return null
        if (assist.site.usesHttp && !assist.config.localAccess) return null
        if (runCatching { assist.checkRoute(); session.checkRoute() }.isFailure) return null
        return channel.deviceId
    }
    // A tap or swipe may coincide with a foreground/background handoff. Wait
    // briefly for the subscription, but never resend an ambiguous response.
    private suspend fun notificationChannel(home: Configuration, valid: () -> Boolean): PushChannel? {
        repeat(20) {
            if (!valid()) return null
            val active = location
            if (connected && active != null && active.first.config.sameDelivery(home)) {
                active.first.checkRoute()
                return active.second
            }
            delay(100)
        }
        return null
    }
    suspend fun notificationAction(home: Configuration, receipt: String, name: String, reply: String?,
        valid: () -> Boolean) = notificationChannel(home, valid)?.notificationAction(receipt, name, reply) == true

    suspend fun notificationCleared(home: Configuration, receipt: String, valid: () -> Boolean) {
        notificationChannel(home, valid)?.notificationCleared(receipt)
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
    private var recovery: RestartRecovery? = null
    private var alerts: AlertService? = null
    var connected = false
        private set
    private var rejectedStatusFor: String? = null
    fun statusRejected(home: Configuration) = home.installId != null && home.installId == rejectedStatusFor

    fun attach(client: ViewClient, restartOnly: RestartRecovery? = null) {
        foreground = client
        recovery = restartOnly
        restart()
    }

    fun trackingChanged() { foreground?.refreshStatus() }

    fun messagesChanged() {
        if (foreground != null) restart()
    }

    fun detach(client: ViewClient) {
        if (foreground !== client) return
        foreground = null
        recovery = null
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
        val restartOnly = recovery
        val active = foreground
        // No dashboard means no foreground camera, apps, protection, sensors or reboot.
        val client = active.takeIf { restartOnly == null }
        val service = alerts
        service?.state(false)
        val routes = active?.routes ?: service?.let { HomeRoutes(it, backgroundLocation = true) } ?: return
        val store = SettingsStore(routes.app)
        val options = AlertOptions(routes.app)
        fun interested(saved: Configuration): Boolean {
            // Interactive commands work without POST_NOTIFICATIONS or a running alert service.
            if (restartOnly != null) return restartOnly.allowed(saved, restartOnly.origin,
                routes.currentFor(saved.network), ManagedDevice(routes.app).isOwner())
            if (client != null && saved.registered) return true
            return options.permitted() && saved.wantsDelivery(client != null, service != null,
                options.enabled(saved, "messages"), options.enabled(saved, "find"), options.background(saved))
        }
        fun permittedRoute(home: Configuration) = active != null ||
            ConnectionPolicy.allowed(routes.app, home) { routes.currentFor(home.network) }
        worker = scope.launch {
            val owner = coroutineContext.job
            val backoff = DeliveryBackoff()
            var localUntil = 0L
            var legacyServer = false
            var waiting = false
            var noRoute: String? = null
            var reconnecting = false
            while (isActive) {
                val saved = store.read() ?: return@launch
                if (!interested(saved)) return@launch
                // Do not open or probe a remote route while away. Network callbacks
                // usually wake us first. A redacted SSID can become readable later.
                if (!permittedRoute(saved)) {
                    if (!waiting) service?.state(false, waitingForWifi = true)
                    waiting = true
                    delay(60_000)
                    continue
                }
                if (waiting) service?.state(false)
                waiting = false
                val network = routes.activeNetwork
                val normal = routes.resolve(saved, push = !saved.foregroundTextOnly)
                val apps = if (client != null && saved.manageApps)
                    saved.appRoute(routes.currentFor(saved.network), legacyServer) else null
                val alternate = apps?.usesHttp == false && normal?.usesHttp == true && saved.localAccess
                val local = alternate && android.os.SystemClock.elapsedRealtime() < localUntil
                val site = if (local) normal else apps ?: normal
                if (network == null || site == null || saved.foregroundTextOnly &&
                    saved.reportRoute(routes.currentFor(saved.network))?.origin != site.origin) {
                    val reason = if (network == null) "offline" else "network"
                    if (noRoute != reason) ConnectionPolicy.record(routes.app, saved, reason)
                    noRoute = reason
                    delay(5_000)
                    continue
                }
                noRoute = null
                // Guard refresh, WebSocket authentication, subscriptions, receipts and late callbacks.
                // Changing the home, network, permissions or worker invalidates an old socket.
                fun current(): Configuration {
                    val live = store.read()
                    if (!owner.isActive || live == null || !saved.sameDelivery(live) ||
                        network != routes.activeNetwork || !interested(live) || !permittedRoute(live) ||
                        restartOnly != null && site.origin != restartOnly.origin ||
                        live.foregroundTextOnly && live.reportRoute(routes.currentFor(live.network))?.origin != site.origin) throw ConnectionFailure(Problem.NETWORK)
                    return live
                }
                fun permissions() = DevicePermissions.read(routes.app, current(), client != null,
                    service != null && restartOnly == null)
                val session = Session.forDelivery(routes, saved, site, legacyServer) { current() }
                var opened = false
                fun failure(cause: Throwable) {
                    if (owner.isActive && store.read()?.sameDelivery(saved) == true) {
                        ConnectionPolicy.record(routes.app, saved, ConnectionPolicy.error(cause), attempt = !opened)
                        reconnecting = true
                    }
                }
                ConnectionPolicy.record(routes.app, saved, "connecting")
                try {
                    session.withDevice(routes.app, subscribe = true, permissions = ::permissions,
                        notificationCommands = restartOnly == null,
                        cameraPopup = client != null && CameraPopup.allowed(saved)) { protocol ->
                        // An older integration can manage apps only over HTTPS. Reopen once on the
                        // paired route, never in response to a key mismatch or rejected LAN request.
                        if (apps?.usesHttp == true && saved.secureHome && protocol.offered("managed_apks") &&
                            !protocol.offered("managed_apps_lan_v1")) {
                            legacyServer = true
                            return@withDevice
                        }
                        val window = restartOnly?.let { RestartRecovery.Window() }
                        val push = PushChannel(protocol, acceptEvent = { window?.accepts(it) != false }, eligible = {
                            session.checkRoute()
                            client?.eligible(current()) == true
                        }, cameraReady = { request ->
                            session.checkRoute()
                            client?.cameraReady(request, current()) == true
                        }, refresh = { client?.refreshStatus() }, reportResult = { accepted ->
                            session.checkRoute()
                            if (accepted) backoff.reset()
                            else ConnectionPolicy.record(routes.app, saved, "invalid_report")
                            if (client != null) rejectedStatusFor = if (accepted) null else saved.installId
                        })
                        push.zoneUpdate = { result ->
                            session.checkRoute()
                            TrackingState(routes.app, current()).syncZones(result)
                        }
                        session.checkRoute()
                        opened = true
                        ConnectionPolicy.record(routes.app, saved,
                            if (reconnecting) "reconnected" else "connected", attempt = true)
                        connected = saved.deliveryEnabled
                        if (connected) service?.state(true)
                        coroutineScope {
                            val packages = if (client != null && apps != null && !local)
                                com.smartqasa.view.apps.AppDelivery.attach(this, routes.app, protocol, session, ::current, client::interactive)
                            else null
                            extension = packages
                            push.extension = packages
                            location = session to push
                            val reports = if (window != null) launch {
                                window.report(push, ::permissions)
                            } else launch {
                                val plan = SensorPlan.read(routes.app, saved)
                                val events = if (push.supportsSensorUpdates && plan.enabled &&
                                    (client != null || plan.background)) push.sensors.listen(routes.app, saved) else null
                                if (events != null) sensorOwner = saved.installId
                                // A network change can cancel the listener and its queue while
                                // reconnecting. Remember only the previous Android network handle.
                                if (events != null && saved.phoneSensors.any {
                                    it.startsWith("phone_wifi_") || it == "phone_network_type" || it == "phone_ipv6_addresses"
                                }) {
                                    val previous = sensorRoute
                                    if (client == null && previous?.first == saved.installId &&
                                        previous?.second != network) push.sensors.request("connectivity")
                                    sensorRoute = saved.installId to network
                                } else sensorRoute = null
                                try {
                                    if (client != null) client.report(session, push, ::current, ::permissions)
                                    else if (push.supportsPermissions)
                                        push.backgroundPermissions(routes.app, {
                                            session.checkRoute()
                                            current()
                                        }, !session.site.usesHttp, session.site)
                                } finally {
                                    events?.close()
                                }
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
                                    if (window != null && event.opt("kind") == "command") {
                                        if (window.accepts(event)) active?.handle(event, live, session, negotiated = true)
                                        continue
                                    }
                                    if (event.opt("kind") == "command" && event.opt("message") == CameraPopup.MESSAGE) {
                                        if (protocol.supportsCameraPopup) client?.camera(event, live, session)
                                        continue
                                    }
                                    if (event.opt("message") == SensorCommand.MESSAGE && event.opt("kind") == "command") {
                                        if (push.supportsSensorUpdates)
                                            push.sensors.command(routes.app, live, event, client != null)
                                        continue
                                    }
                                    if (event.opt("kind") == "notification" && event.has("data")) {
                                        val status = if (event.has("device_command")) {
                                            if (!protocol.supportsNotificationCommands) "unsupported"
                                            else NotificationCommands.receive(routes.app, live, event,
                                                client != null, push.sensors.takeIf { push.supportsSensorUpdates }) { request ->
                                                client?.notificationControl(request, live, session) ?: Outcome.DENIED
                                            }
                                        } else HomeNotifications.receive(routes.app, live, event)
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
                                if (location?.second === push) {
                                    location = null
                                    sensorOwner = null
                                }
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
                    failure(e)
                } catch (e: ViewFailure) {
                    failure(e)
                    if (!saved.retryDelivery(e.reason)) return@launch
                } catch (e: Exception) {
                    failure(e)
                    // A previously approved local connection can carry ordinary controls only.
                    if (alternate && !local) localUntil = android.os.SystemClock.elapsedRealtime() + 120_000
                } finally {
                    if (opened) ConnectionPolicy.record(routes.app, saved, "disconnected")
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
