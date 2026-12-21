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

internal object Delivery {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var worker: Job? = null
    private var foreground: ViewClient? = null
    private var alerts: AlertService? = null
    var connected = false
        private set

    fun attach(client: ViewClient) {
        foreground = client
        restart()
    }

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
                options.enabled(saved, "messages"), options.enabled(saved, "find"))
        }
        worker = scope.launch {
            val owner = coroutineContext.job
            var backoff = 2_000L
            while (isActive) {
                val saved = store.read() ?: return@launch
                if (!interested(saved)) return@launch
                val network = routes.activeNetwork
                val site = routes.resolve(saved, push = !saved.foregroundTextOnly)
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
                val session = Session.forDelivery(routes, saved, site) { current() }
                try {
                    session.withDevice(routes.app, subscribe = true, permissions = ::permissions) { protocol ->
                        val push = PushChannel(protocol, eligible = {
                            session.checkRoute()
                            client?.eligible(current()) == true
                        }, refresh = { client?.refreshStatus() })
                        backoff = 2_000L
                        session.checkRoute()
                        connected = saved.deliveryEnabled
                        if (connected) service?.state(true)
                        coroutineScope {
                            val reports = launch {
                                if (client != null) client.report(session, push, ::current, ::permissions)
                                else if (push.supportsPermissions) push.backgroundPermissions(routes.app, ::current)
                            }
                            // Also close an idle subscription if Android stops exposing the SSID.
                            val watch = launch {
                                while (isActive) {
                                    delay(10_000)
                                    session.checkRoute()
                                }
                            }
                            try {
                                while (isActive) {
                                    val event = push.nextConfirmed()
                                    session.checkRoute()
                                    val live = current()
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
                                reports.cancel()
                                watch.cancel()
                            }
                        }
                    }
                } catch (e: CancellationException) {
                    if (!isActive) throw e
                } catch (e: ViewFailure) {
                    if (e.reason != ViewError.UNAVAILABLE && e.reason != ViewError.INVALID) return@launch
                } catch (_: Exception) {
                    // A transient transport failure discards all receipts and pending work.
                } finally {
                    if (isActive) {
                        connected = false
                        service?.state(false)
                    }
                }
                delay(backoff)
                backoff = (backoff * 2).coerceAtMost(60_000L)
            }
        }
    }
}
