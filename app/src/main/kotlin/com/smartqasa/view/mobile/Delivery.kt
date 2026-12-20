package com.smartqasa.view.mobile

import com.smartqasa.view.SettingsStore
import com.smartqasa.view.connection.Session
import com.smartqasa.view.connection.HomeRoutes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/** One authenticated Mobile App subscription. Only notices can outlive the dashboard. */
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
        if (service != null && worker?.isActive == true) service.state(connected) else restart()
    }

    private fun restart() {
        worker?.cancel()
        connected = false
        val routes = foreground?.routes ?: alerts?.let { HomeRoutes(it) } ?: return
        val store = SettingsStore(routes.app)
        val options = AlertOptions(routes.app)
        worker = scope.launch {
            while (isActive) {
                val saved = store.read() ?: return@launch
                if (saved.credential.isNullOrEmpty() || saved.webhook == null) return@launch
                val controls = foreground != null && (saved.commands || saved.remoteAudio ||
                    (saved.remoteDisplay || saved.remoteUpdates) && saved.display.kiosk)
                val local = saved.localMessagesOnly
                if (local) {
                    if (foreground == null || !options.permitted() || !options.enabled(saved, "messages")) return@launch
                } else if (!controls && (alerts == null || !options.any(saved))) return@launch
                val site = routes.resolve(saved, push = !local)
                if (site == null || site.usesHttp != local) {
                    alerts?.state(false)
                    delay(15_000)
                    continue
                }
                try {
                    val session = Session(routes, saved, site, push = !local)
                    val hook = withContext(Dispatchers.IO) { session.hook() }
                    session.connected { wire ->
                        val push = PushChannel(wire, hook)
                        withTimeout(10_000) { push.subscribe() }
                        connected = !local
                        if (!local) alerts?.state(true)
                        while (isActive) {
                            val event = push.nextConfirmed()
                            val current = store.read() ?: break
                            if (current.webhook != saved.webhook || current.credential != saved.credential ||
                                routes.resolve(current, push = !local)?.origin != site.origin) break
                            if (local) {
                                if (foreground == null || !options.enabled(current, "messages")) break
                                options.localMessage(current, event)
                                continue
                            }
                            val message = event.optString("message")
                            val locate = message == "command_volume_level" && alerts != null &&
                                notice(event, false, options.enabled(current, "find")) == Notice.MAX_ALARM
                            if (message == "view_maintenance" || (message == "command_volume_level" && !locate)) {
                                foreground?.handle(event, current, site)
                            } else alerts?.receive(current, event)
                        }
                    }
                } catch (e: CancellationException) {
                    if (!isActive) throw e
                } catch (_: Exception) {
                    // No logging of notification payloads, tokens or webhook URLs.
                } finally {
                    if (isActive) {
                        connected = false
                        alerts?.state(false)
                    }
                }
                delay(15_000)
            }
        }
    }
}
