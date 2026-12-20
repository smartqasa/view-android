package com.smartqasa.view.mobile

import com.smartqasa.view.SettingsStore
import com.smartqasa.view.connection.Session
import com.smartqasa.view.connection.currentNetwork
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
        val context = (foreground?.context ?: alerts?.applicationContext) ?: return
        val store = SettingsStore(context)
        val options = AlertOptions(context)
        worker = scope.launch {
            while (isActive) {
                val saved = store.read() ?: return@launch
                if (saved.credential.isNullOrEmpty() || saved.webhook == null) return@launch
                val controls = foreground != null && (saved.commands || saved.remoteAudio ||
                    (saved.remoteDisplay || saved.remoteUpdates) && saved.display.kiosk)
                if (!controls && (alerts == null || !options.any(saved))) return@launch
                val site = saved.controlRoute(context.currentNetwork())
                if (site == null || site.usesHttp) {
                    alerts?.state(false)
                    delay(15_000)
                    continue
                }
                try {
                    val session = Session(context, saved, site, push = true)
                    val hook = withContext(Dispatchers.IO) { session.hook() }
                    session.connected { wire ->
                        val push = PushChannel(wire, hook)
                        withTimeout(10_000) { push.subscribe() }
                        connected = true
                        alerts?.state(true)
                        while (isActive) {
                            val event = push.nextConfirmed()
                            val current = store.read() ?: break
                            if (current.webhook != saved.webhook || current.credential != saved.credential ||
                                current.controlRoute(context.currentNetwork())?.origin != site.origin) break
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
