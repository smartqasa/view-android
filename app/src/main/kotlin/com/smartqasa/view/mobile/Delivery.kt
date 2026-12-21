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
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject

/** One subscription per registration. The legacy dashboard-only path can show plain text only. */
internal fun Configuration.wantsDelivery(inFront: Boolean, service: Boolean, messages: Boolean, find: Boolean) =
    inFront && (controlsEnabled || foregroundTextOnly && messages) ||
        service && deliveryEnabled && (messages || find)

internal enum class Destination { TEXT, ALERT, CONTROL, CAPTURE }

internal fun Configuration.destination(event: JSONObject, inFront: Boolean, messages: Boolean, find: Boolean): Destination? {
    val message = event.opt("message") as? String ?: return null
    val kind = notice(event, messages, find)
    if (foregroundTextOnly) return Destination.TEXT.takeIf { inFront && kind == Notice.MESSAGE }
    if (!deliveryEnabled) return null
    if (message == CaptureRequest.MESSAGE) return Destination.CAPTURE.takeIf { inFront && display.kiosk && capture }
    if (kind != null) return Destination.ALERT
    // The alarm prelude is part of Find my phone, even when ordinary volume control is enabled.
    if (notice(event, false, true) == Notice.MAX_ALARM) return null
    return Destination.CONTROL.takeIf { inFront && controlsEnabled &&
        (message == "view_maintenance" || message == "command_volume_level") }
}

internal object Delivery {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var worker: Job? = null
    private var foreground: MobileApp? = null
    private var alerts: AlertService? = null
    var connected = false
        private set

    fun attach(client: MobileApp) {
        foreground = client
        restart()
    }

    fun messagesChanged() {
        if (foreground != null) restart()
    }

    fun detach(client: MobileApp) {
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
            if (client != null && saved.controlsEnabled) return true
            return options.permitted() && saved.wantsDelivery(client != null, service != null,
                options.enabled(saved, "messages"), options.enabled(saved, "find"))
        }
        worker = scope.launch {
            val owner = coroutineContext.job
            while (isActive) {
                val saved = store.read() ?: return@launch
                if (!interested(saved)) return@launch
                val network = routes.activeNetwork
                val site = routes.resolve(saved, push = !saved.foregroundTextOnly)
                if (network == null || site == null) {
                    delay(5_000)
                    continue
                }
                // Guard refresh, WebSocket authentication, subscriptions, receipts and late callbacks.
                // Changing the home, network, permissions or worker invalidates an old socket.
                fun current(): Configuration {
                    val live = store.read()
                    if (!owner.isActive || live == null || !saved.sameDelivery(live) ||
                        network != routes.activeNetwork || !interested(live)) throw ConnectionFailure(Problem.NETWORK)
                    return live
                }
                val session = Session.forDelivery(routes, saved, site) { current() }
                try {
                    val hook = withContext(Dispatchers.IO) { session.hook() }
                    session.connected { wire ->
                        val push = PushChannel(wire, hook)
                        withTimeout(10_000) { push.subscribe() }
                        session.checkRoute()
                        connected = saved.deliveryEnabled
                        if (connected) service?.state(true)
                        coroutineScope {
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
                                    val notify = options.permitted()
                                    when (live.destination(event, client != null,
                                        notify && options.enabled(live, "messages"),
                                        notify && options.enabled(live, "find"))) {
                                        Destination.TEXT -> options.localMessage(live, event)
                                        Destination.ALERT -> service?.receive(live, event)
                                        Destination.CONTROL -> client?.handle(event, live, session)
                                        Destination.CAPTURE -> client?.capture(event, live, session, push)
                                        null -> Unit
                                    }
                                }
                            } finally {
                                watch.cancel()
                            }
                        }
                    }
                } catch (e: CancellationException) {
                    if (!isActive) throw e
                } catch (_: Exception) {
                    // No logging of notification payloads, tokens or webhook URLs.
                } finally {
                    if (isActive) {
                        connected = false
                        service?.state(false)
                    }
                }
                delay(5_000)
            }
        }
    }
}
