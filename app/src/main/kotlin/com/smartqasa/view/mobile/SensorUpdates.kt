package com.smartqasa.view.mobile

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import com.smartqasa.view.Configuration
import com.smartqasa.view.Product
import com.smartqasa.view.R
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.time.Instant

internal enum class SensorFrequency(val wire: String, val label: Int) {
    NORMAL("normal", R.string.sensor_normal),
    CHARGING("fast_while_charging", R.string.sensor_charging),
    ALWAYS("fast_always", R.string.sensor_always);

    fun interval(charging: Boolean): Long =
        if (this == ALWAYS || this == CHARGING && charging) 60_000L else NORMAL_INTERVAL

    companion object {
        const val NORMAL_INTERVAL = 15 * 60_000L
        fun default(kiosk: Boolean) = if (kiosk) CHARGING else NORMAL
        fun parse(value: String?) = entries.firstOrNull { it.wire == value }
    }
}

/** Consent to read in the background is local. A frequency change never grants it. */
internal data class SensorPlan(val frequency: SensorFrequency, val enabled: Boolean,
    val remote: Boolean, val background: Boolean) {
    fun fields(trigger: String? = null) = JSONObject().put("enabled", enabled)
        .put("remote", remote).put("background", background).put("frequency", frequency.wire).apply {
            if (trigger != null && enabled) put("trigger", trigger)
        }

    companion object {
        const val KEY = "sensor_updates_v1"
        const val PHONE_TRIGGER = "phone_last_update_trigger"
        private fun prefs(app: Context) = app.getSharedPreferences("sensor_updates", Context.MODE_PRIVATE)
        private fun matches(app: Context, home: Configuration) = home.installId != null &&
            prefs(app).getString("id", null) == home.installId &&
            prefs(app).getString("origin", null) == home.dashboard.origin

        fun read(app: Context, home: Configuration): SensorPlan {
            val options = prefs(app).takeIf { matches(app, home) }
            val mode = SensorFrequency.parse(options?.getString("frequency", null))
                ?: SensorFrequency.default(Product.kiosk || home.display.kiosk)
            val enabled = home.registered && home.reports
            // An HTTP-only dashboard may share foreground readings without authorizing commands.
            val remote = enabled && home.deliveryEnabled
            return SensorPlan(mode, enabled, remote, remote &&
                options?.getBoolean("background", false) == true)
        }

        fun retain(app: Context, home: Configuration) {
            if (!matches(app, home)) {
                if (prefs(app).contains("id")) prefs(app).edit { clear() }
            } else if (home.foregroundTextOnly) prefs(app).edit { remove("background") }
        }

        fun set(app: Context, home: Configuration, mode: SensorFrequency? = null, background: Boolean? = null) {
            if (!home.registered || background == true && (!home.deliveryEnabled || !home.reports)) return
            prefs(app).edit {
                if (!matches(app, home)) clear()
                putString("id", home.installId)
                putString("origin", home.dashboard.origin)
                if (mode != null) putString("frequency", mode.wire)
                if (background != null) putBoolean("background", background)
            }
        }
    }
}

internal data class SensorCommand(val frequency: SensorFrequency?) {
    companion object {
        const val MESSAGE = "view_sensors"
        fun parse(event: JSONObject, now: Long = Instant.now().epochSecond): SensorCommand? {
            if (event.opt("kind") != "command" || event.opt("message") != MESSAGE ||
                !event.optString("hass_confirm_id").matches(Regex("[0-9a-f]{32}"))) return null
            val body = event.optJSONObject("data") ?: return null
            val issued = body.opt("issued_at")
            if (issued !is Long && issued !is Int || (issued as Number).toLong() !in (now - 30)..(now + 10)) return null
            if (body.length() != 3 || !body.has("value")) return null
            return when (body.opt("command")) {
                "update_sensors_now" -> if (body.isNull("value")) SensorCommand(null) else null
                "sensor_update_frequency" -> SensorFrequency.parse(body.opt("value") as? String)?.let(::SensorCommand)
                else -> null
            }
        }
    }
}

/** One main-thread wake queue per subscription. Bursts coalesce and cannot displace a manual request. */
internal class SensorSignals {
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private var reason: String? = null
    private var lastEvent = -5_000L
    fun request(trigger: String? = null) {
        if (trigger != null && reason != "manual") reason = trigger
        wake.trySend(Unit)
    }

    fun take(now: Long): String? {
        val pending = reason ?: return null
        if (pending != "manual" && pending != "settings" && now - lastEvent < 5_000) return null
        reason = null
        lastEvent = now
        return pending
    }

    suspend fun pause(millis: Long): Boolean {
        val wait = if (reason != null) minOf(millis, 5_000) else millis
        return withTimeoutOrNull(wait.coerceAtLeast(1)) { wake.receive() } != null
    }

    fun command(app: Context, home: Configuration, event: JSONObject, foreground: Boolean): Boolean {
        val command = SensorCommand.parse(event) ?: return false
        return applyCommand(app, home, command, foreground)
    }

    fun applyCommand(app: Context, home: Configuration, command: SensorCommand, foreground: Boolean): Boolean {
        val plan = SensorPlan.read(app, home)
        if (!plan.remote || !foreground && !plan.background) return false
        if (command.frequency != null) SensorPlan.set(app, home, mode = command.frequency)
        request(if (command.frequency == null) "manual" else "settings")
        return true
    }

    /** Only the reason is remembered. Read the actual values from Android after checking consent. */
    fun listen(app: Context, home: Configuration): AutoCloseable {
        if (!home.registered || !home.reports) return AutoCloseable {}
        val radios = SensorRadios(app.applicationContext, home) { request(it) }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_POWER_CONNECTED)
            addAction(Intent.ACTION_POWER_DISCONNECTED)
            addAction(Intent.ACTION_BATTERY_CHANGED)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
            if ("phone_power_save" in home.phoneSensors)
                addAction(android.os.PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
            if (radios.wifi) addAction(android.net.wifi.WifiManager.WIFI_STATE_CHANGED_ACTION)
        }
        val receiver = object : BroadcastReceiver() {
            private var battery: Pair<Int, Int>? = null
            override fun onReceive(context: Context, intent: Intent) {
                val trigger = when (intent.action) {
                    Intent.ACTION_BATTERY_CHANGED -> {
                        val latest = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) to
                            intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)
                        val prior = battery
                        battery = latest
                        if (prior == null || latest == prior) return
                        if (latest.second != prior.second) "charging" else "battery"
                    }
                    Intent.ACTION_POWER_CONNECTED, Intent.ACTION_POWER_DISCONNECTED -> "charging"
                    Intent.ACTION_SCREEN_ON, Intent.ACTION_SCREEN_OFF -> "screen"
                    android.os.PowerManager.ACTION_POWER_SAVE_MODE_CHANGED -> "power"
                    android.net.wifi.WifiManager.WIFI_STATE_CHANGED_ACTION -> "wifi"
                    else -> return
                }
                if (!isInitialStickyBroadcast) request(trigger)
            }
        }
        val active = runCatching {
            ContextCompat.registerReceiver(app, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        }.isSuccess
        return AutoCloseable {
            radios.close()
            if (active) runCatching { app.unregisterReceiver(receiver) }
        }
    }
}
