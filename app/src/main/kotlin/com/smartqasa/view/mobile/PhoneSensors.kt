package com.smartqasa.view.mobile

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import com.smartqasa.view.kiosk.Levels
import com.smartqasa.view.kiosk.Sound
import kotlin.math.roundToInt

/** One foreground sample. No listeners, stored readings, network identifiers or permission requests. */
internal object PhoneSensors {
    fun read(context: Context, selected: Set<String>): Map<String, Any> {
        if (selected.isEmpty()) return emptyMap()
        val snapshot = Snapshot(context)
        return buildMap {
            for (key in selected) {
                // A missing setting or restricted service must not prevent the rest of the status report.
                val value = try {
                    snapshot.value(key)
                } catch (_: RuntimeException) {
                    null
                }
                if (value != null) put(key, value)
            }
        }
    }

    private class Snapshot(private val context: Context) {
        private val wifi by lazy { context.applicationContext.getSystemService(WifiManager::class.java) }
        private val connectivity by lazy { context.getSystemService(ConnectivityManager::class.java) }
        private val network by lazy { connectivity.activeNetwork }
        private val capabilities by lazy { network?.let { connectivity.getNetworkCapabilities(it) } }
        private val link by lazy {
            val active = capabilities
            if (active?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) != true) null
            else if (Build.VERSION.SDK_INT >= 31) active.transportInfo as? WifiInfo
            else {
                @Suppress("DEPRECATION")
                wifi.connectionInfo
            }
        }
        private val audio by lazy { context.getSystemService(AudioManager::class.java) }
        private val levels by lazy { Levels(context) }
        private val battery by lazy {
            context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                ?.takeIf { it.getBooleanExtra(BatteryManager.EXTRA_PRESENT, true) }
        }

        private fun setting(name: String) = Settings.System.getInt(context.contentResolver, name, -1)
        private fun toggle(name: String) = when (setting(name)) {
            0 -> false
            1 -> true
            else -> null
        }

        fun value(key: String): Any? = when (key) {
            "phone_wifi_enabled" -> when (wifi.wifiState) {
                WifiManager.WIFI_STATE_ENABLED -> true
                WifiManager.WIFI_STATE_DISABLED -> false
                else -> null
            }
            "phone_wifi_connected" -> if (network == null) false
                else capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
            "phone_wifi_signal" -> link?.rssi?.takeIf { it in -126..0 }
            "phone_wifi_frequency" -> link?.frequency?.takeIf { it in 1..100_000 }
            "phone_wifi_link_speed" -> link?.linkSpeed?.takeIf { it in 1..100_000 }
            "phone_screen_brightness" -> setting(Settings.System.SCREEN_BRIGHTNESS)
                .takeIf { it in 0..255 }?.let { (it * 100.0 / 255).roundToInt() }
            "phone_brightness_auto" -> toggle(Settings.System.SCREEN_BRIGHTNESS_MODE)
            "phone_screen_timeout" -> setting(Settings.System.SCREEN_OFF_TIMEOUT)
                .takeIf { it in 0..86_400_000 }?.div(1_000)
            "phone_rotation_auto" -> toggle(Settings.System.ACCELEROMETER_ROTATION)
            "phone_volume_media" -> levels.read(Sound.MEDIA)?.percent
            "phone_volume_alarm" -> levels.read(Sound.ALARM)?.percent
            "phone_volume_notification" -> levels.read(Sound.NOTIFICATION)?.percent
            "phone_volume_ring" -> levels.read(Sound.RING)?.percent
            "phone_volume_call" -> levels.read(Sound.CALL)?.percent
            "phone_volume_system" -> levels.read(Sound.SYSTEM)?.percent
            "phone_ringer_mode" -> when (audio.ringerMode) {
                AudioManager.RINGER_MODE_SILENT -> "silent"
                AudioManager.RINGER_MODE_VIBRATE -> "vibrate"
                AudioManager.RINGER_MODE_NORMAL -> "normal"
                else -> null
            }
            "phone_music_active" -> audio.isMusicActive
            "phone_battery_state" -> when (battery?.getIntExtra(BatteryManager.EXTRA_STATUS, -1)) {
                BatteryManager.BATTERY_STATUS_CHARGING -> "charging"
                BatteryManager.BATTERY_STATUS_DISCHARGING -> "discharging"
                BatteryManager.BATTERY_STATUS_FULL -> "full"
                BatteryManager.BATTERY_STATUS_NOT_CHARGING -> "not_charging"
                else -> null
            }
            "phone_charger_type" -> when (val source = battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED, -1)) {
                0 -> "none"
                BatteryManager.BATTERY_PLUGGED_AC -> "ac"
                BatteryManager.BATTERY_PLUGGED_USB -> "usb"
                BatteryManager.BATTERY_PLUGGED_WIRELESS -> "wireless"
                else -> if (Build.VERSION.SDK_INT >= 33 && source == BatteryManager.BATTERY_PLUGGED_DOCK)
                    "dock" else null
            }
            "phone_battery_temperature" -> battery?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
                ?.takeIf { it in -500..1_000 }?.let { it / 10.0 }
            "phone_power_save" -> context.getSystemService(PowerManager::class.java).isPowerSaveMode
            else -> null
        }
    }
}
