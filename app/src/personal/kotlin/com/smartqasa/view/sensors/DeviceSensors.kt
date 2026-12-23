package com.smartqasa.view.sensors

import android.Manifest.permission
import android.app.AppOpsManager
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Build
import android.os.Process
import android.provider.Settings
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.NotificationManagerCompat
import androidx.core.location.LocationManagerCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.smartqasa.view.mobile.LocationSharing
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Optional personal readings. Permission requests happen only on an individual switch tap. */
internal class DeviceSensors(private val activity: AppCompatActivity) : DefaultLifecycleObserver {
    private var pending: Pair<String, (Boolean) -> Unit>? = null
    private val permissions = activity.registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { finish() }
    private val special = activity.registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { finish() }
    private var session: SensorWindow? = null

    init { activity.lifecycle.addObserver(this) }

    override fun onStart(owner: LifecycleOwner) {
        session = SensorWindow().also { visible = it }
    }

    override fun onStop(owner: LifecycleOwner) {
        if (session === visible) visible = null
        session?.clear()
        session = null
    }

    private fun finish() {
        val (key, done) = pending ?: return
        pending = null
        done(granted(activity, key))
    }

    fun request(key: String, done: (Boolean) -> Unit) {
        if (key !in keys || pending != null) return done(false)
        if (granted(activity, key)) return done(true)
        pending = key to done
        try {
            when (key) {
                in notifications -> special.launch(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                "phone_last_used_app" -> special.launch(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
                else -> permissions.launch(required(key).toTypedArray())
            }
        } catch (_: RuntimeException) {
            // A restricted device can have no settings activity for special access.
            finish()
        }
    }

    companion object {
        val groups: Map<String, Map<String, String>> = linkedMapOf(
            "Battery and storage" to linkedMapOf(
                "phone_battery_health" to "Battery health",
                "phone_battery_cycle_count" to "Battery cycle count",
                "phone_battery_power" to "Battery power",
                "phone_remaining_charge_time" to "Remaining charge time",
                "phone_internal_storage" to "Internal storage free",
                "phone_external_storage" to "External storage free",
            ),
            "Network and location" to linkedMapOf(
                "phone_network_type" to "Network type",
                "phone_wifi_connection" to "Wi-Fi connection",
                "phone_wifi_bssid" to "Wi-Fi BSSID",
                "phone_wifi_ip_address" to "Wi-Fi IP address",
                "phone_ipv6_addresses" to "IPv6 addresses",
                "phone_hotspot_state" to "Hotspot state",
                "phone_public_ip" to "Public IP address (via ipify.org)",
                "phone_geocoded_location" to "Geocoded location",
                "phone_total_rx_gb" to "Total data received",
                "phone_total_tx_gb" to "Total data sent",
                "phone_mobile_rx_gb" to "Mobile data received",
                "phone_mobile_tx_gb" to "Mobile data sent",
            ),
            "Cellular" to linkedMapOf(
                "phone_phone_state" to "Phone state",
                "phone_mobile_data" to "Mobile data",
                "phone_mobile_data_roaming" to "Mobile data roaming",
                "phone_sim_1" to "SIM 1",
                "phone_sim_2" to "SIM 2",
                "phone_data_network_type_1" to "Data network type (SIM 1)",
                "phone_data_network_type_2" to "Data network type (SIM 2)",
                "phone_signal_strength_1" to "Signal strength (SIM 1)",
                "phone_signal_strength_2" to "Signal strength (SIM 2)",
            ),
            "Bluetooth and NFC" to linkedMapOf(
                "phone_bluetooth_state" to "Bluetooth state",
                "phone_bluetooth_connection" to "Bluetooth connections",
                "phone_beacon_monitor" to "Nearby Bluetooth beacons",
                "phone_ble_transmitter" to "View BLE transmitter",
                "phone_nfc_state" to "NFC state",
            ),
            "Display and appearance" to linkedMapOf(
                "phone_screen_orientation" to "Screen orientation",
                "phone_screen_rotation" to "Screen rotation",
                "phone_hinge_status" to "Hinge status",
                "phone_accent_color" to "Accent color",
                "phone_tonal_palette" to "Tonal palette",
            ),
            "Audio and alarms" to linkedMapOf(
                "phone_audio_mode" to "Audio mode",
                "phone_headphones" to "Headphones",
                "phone_speakerphone" to "Speakerphone",
                "phone_mic_muted" to "Microphone muted",
                "phone_do_not_disturb" to "Do Not Disturb",
                "phone_next_alarm" to "Next alarm",
                "phone_volume_accessibility" to "Accessibility volume",
                "phone_volume_assistant" to "Assistant volume",
                "phone_volume_dtmf" to "Dial pad volume",
            ),
            "Apps and notifications" to linkedMapOf(
                "phone_last_used_app" to "Last used app",
                "phone_active_notification_count" to "Active notification count",
                "phone_last_notification" to "Last notification (app only)",
                "phone_last_removed_notification" to "Last removed notification (app only)",
                "phone_media_session" to "Media session (app only)",
            ),
            "Environment and movement" to linkedMapOf(
                "phone_light" to "Light sensor",
                "phone_pressure" to "Pressure sensor",
                "phone_proximity" to "Proximity sensor",
                "phone_steps" to "Steps since restart",
            ),
            "Android and security" to linkedMapOf(
                "phone_os_version" to "OS version",
                "phone_security_patch" to "Security patch",
                "phone_current_time_zone" to "Current time zone",
                "phone_last_reboot" to "Last reboot",
                "phone_device_locked" to "Device locked",
                "phone_device_secure" to "Device secure",
                "phone_keyguard_locked" to "Keyguard locked",
                "phone_keyguard_secure" to "Keyguard secure",
                "phone_doze" to "Doze mode",
                "phone_work_profile" to "Work profile",
            ),
            "View app" to linkedMapOf(
                "phone_app_importance" to "App importance",
                "phone_app_inactive" to "App inactive",
                "phone_app_memory" to "App memory",
                "phone_app_standby_bucket" to "App standby bucket",
                "phone_app_rx_gb" to "App data received",
                "phone_app_tx_gb" to "App data sent",
                "phone_last_update_trigger" to "Phone sensor update trigger",
            ),
        )
        private val keys = groups.values.flatMap { it.keys }.toSet()
        private val notifications = setOf("phone_active_notification_count", "phone_last_notification",
            "phone_last_removed_notification", "phone_media_session")
        private val precise = listOf(permission.ACCESS_COARSE_LOCATION, permission.ACCESS_FINE_LOCATION)
        // Background reads must be passive. No location fixes, Internet lookups, BLE scans,
        // continuous hardware, usage history queries or events from a foreground window.
        internal val passive = setOf(
            "phone_network_type", "phone_wifi_connection", "phone_wifi_bssid", "phone_wifi_ip_address",
            "phone_ipv6_addresses", "phone_hotspot_state", "phone_total_rx_gb", "phone_total_tx_gb",
            "phone_mobile_rx_gb", "phone_mobile_tx_gb", "phone_bluetooth_state", "phone_bluetooth_connection",
            "phone_ble_transmitter", "phone_nfc_state", "phone_screen_orientation", "phone_screen_rotation",
            "phone_accent_color", "phone_tonal_palette", "phone_active_notification_count",
            "phone_last_notification", "phone_media_session",
        ) + groups.getValue("Battery and storage").keys + groups.getValue("Cellular").keys +
            groups.getValue("Audio and alarms").keys + groups.getValue("Android and security").keys +
            groups.getValue("View app").keys
        @Volatile internal var visible: SensorWindow? = null
            private set

        internal fun required(key: String): List<String> = when (key) {
            in groups.getValue("Cellular") -> listOf(permission.READ_PHONE_STATE)
            "phone_steps" -> if (Build.VERSION.SDK_INT >= 29) listOf(permission.ACTIVITY_RECOGNITION) else emptyList()
            "phone_wifi_bssid", "phone_wifi_connection", "phone_geocoded_location" -> precise
            "phone_bluetooth_state", "phone_bluetooth_connection" ->
                if (Build.VERSION.SDK_INT >= 31) listOf(permission.BLUETOOTH_CONNECT) else emptyList()
            "phone_beacon_monitor" ->
                if (Build.VERSION.SDK_INT >= 31) precise + permission.BLUETOOTH_SCAN else precise
            else -> emptyList()
        }

        fun granted(context: Context, key: String): Boolean = try {
            when (key) {
                !in keys -> false
                in notifications -> if (Build.VERSION.SDK_INT >= 27)
                    context.getSystemService(NotificationManager::class.java)
                        .isNotificationListenerAccessGranted(ComponentName(context, DeviceNotifications::class.java))
                else context.packageName in NotificationManagerCompat.getEnabledListenerPackages(context)
                "phone_last_used_app" -> context.getSystemService(AppOpsManager::class.java)
                    .checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName) ==
                    AppOpsManager.MODE_ALLOWED
                else -> required(key).all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }
            }
        } catch (_: RuntimeException) { false }

        suspend fun granted(context: Context, keys: Set<String>): Set<String> = withContext(Dispatchers.IO) {
            keys.filterTo(mutableSetOf()) { granted(context, it) }
        }

        fun backgroundAllowed(context: Context, key: String): Boolean {
            if (key !in passive || !granted(context, key)) return false
            if (key != "phone_wifi_connection" && key != "phone_wifi_bssid") return true
            return try {
                LocationSharing.background(context) &&
                    LocationManagerCompat.isLocationEnabled(context.getSystemService(LocationManager::class.java))
            } catch (_: RuntimeException) { false }
        }

        fun clear() { visible?.clear() }
        fun retain(permitted: Set<String>) { visible?.retain(permitted.intersect(keys)) }

        suspend fun read(context: Context, keys: Set<String>): Map<String, Any> {
            val window = visible ?: return emptyMap()
            return sample(context, keys, window, window.epoch)
        }

        // Only the reporting layer knows why a new background sample was requested.
        suspend fun background(context: Context, keys: Set<String>): Map<String, Any> =
            sample(context.applicationContext, keys - "phone_last_update_trigger", null, 0L)

        private suspend fun sample(context: Context, keys: Set<String>, window: SensorWindow?, start: Long) = withContext(Dispatchers.IO) {
            val selected = if (window == null) keys.intersect(passive) else
                keys.intersect(DeviceSensors.keys).filterTo(mutableSetOf()) { granted(context, it) }
            val epoch = if (window == null) 0L else
                window.beginSample(start, selected) ?: return@withContext emptyMap<String, Any>()
            if (selected.isEmpty()) return@withContext emptyMap()
            val snapshot = DeviceSnapshot(context, window, epoch)
            fun allowed(key: String) = if (window == null) backgroundAllowed(context, key)
                else visible === window && window.epoch == epoch && granted(context, key)
            selected.map { key ->
                async {
                    try {
                        if (!allowed(key)) return@async null
                        val value = withTimeoutOrNull(3_000) { snapshot.value(key) } ?: return@async null
                        if (!allowed(key)) return@async null
                        key to value
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        // Absent hardware, a permission change or an inaccessible sensor affects only this row.
                        null
                    }
                }
            }.awaitAll().filterNotNull().toMap()
        }
    }
}
