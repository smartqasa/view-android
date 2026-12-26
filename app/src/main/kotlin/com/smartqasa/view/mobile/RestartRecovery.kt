package com.smartqasa.view.mobile

import android.os.SystemClock
import com.smartqasa.view.Configuration
import kotlinx.coroutines.delay
import org.json.JSONObject
import java.time.Instant

/** Bind a missing dashboard to the original registration. A path change ends this attempt. */
internal class RestartRecovery(private val home: Configuration, val origin: String) {
    fun allowed(live: Configuration, source: String, network: String?, owner: Boolean) =
        owner && home.reports && home.commands && live.reports && live.commands &&
            live.display.kiosk && live.deliveryEnabled && home.sameDelivery(live) &&
            home.dashboard.url == live.dashboard.url &&
            source == origin && live.route(network)?.origin == origin && live.deliveryRoute(network)?.origin == origin

    /** One per authenticated subscription. Never carry an acknowledgment across reconnects. */
    class Window(private val clock: () -> Long = SystemClock::elapsedRealtime) {
        private var until = 0L

        fun accepts(event: JSONObject): Boolean = when (event.opt("kind")) {
            "notification" -> !event.has("device_command")
            "command" -> clock() < until && event.opt("message") == "view_maintenance" &&
                event.optJSONObject("data")?.opt("command") == "restart"
            else -> false
        }

        suspend fun report(push: PushChannel, permissions: () -> DevicePermissions) {
            if (!push.supportsPermissions) return
            val backoff = DeliveryBackoff(10_000L)
            while (true) {
                until = 0L
                val fields = JSONObject().put("permissions", permissions().copy(reboot = false).fields())
                    .put("status", JSONObject().put("last_check_in", Instant.now().toString())
                        .put("display_mode", "Kiosk").put("view_remote_maintenance", true))
                if (push.report(fields)) {
                    backoff.reset()
                    until = clock() + PERMISSION_INTERVAL
                    delay(PERMISSION_INTERVAL)
                } else delay(backoff.next())
            }
        }
    }
}
