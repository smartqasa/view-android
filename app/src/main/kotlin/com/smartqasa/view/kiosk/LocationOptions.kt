package com.smartqasa.view.kiosk

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.text.InputType
import android.widget.EditText
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.edit
import androidx.core.location.LocationManagerCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.smartqasa.view.Configuration
import com.smartqasa.view.PersonalLocation
import com.smartqasa.view.Product
import com.smartqasa.view.R
import com.smartqasa.view.mobile.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Part of the existing PIN-protected settings drawer, including its child editors. */
internal class LocationOptions(private val host: AppCompatActivity, private val read: () -> Configuration?,
    private val permissions: () -> Unit, private val locked: () -> Boolean, private val refresh: () -> Unit) {
    private val nearby = host.registerForActivityResult(ActivityResultContracts.RequestPermission()) { refresh() }
    private val time = DateTimeFormatter.ofPattern("MMM d, HH:mm:ss").withZone(ZoneId.systemDefault())

    private fun state() = read()?.let { TrackingState(host, it) }?.takeIf { it.current }
    private fun changed(s: TrackingState) {
        if (!s.current) return
        Tracking.sync(host, s.home)
        AlertService.sync(host, s.home)
        Delivery.trackingChanged()
        refresh()
    }

    private fun DeviceSettings.toggle(s: TrackingState, title: String, key: String, default: Boolean = false,
        detail: String = "") {
        val value = s.flag(key, default)
        sensorSwitch(title, value, detail) {
            if (!s.current) return@sensorSwitch
            s.prefs.edit {
                putBoolean(key, !value)
                if (key == "zoneOnly") remove("member")
            }
            if (key == "history" && value) s.history(clear = true)
            if ((key == "remote" || key == "recovery") && value) Tracking.manual(s, false)
            changed(s)
        }
    }

    private fun DeviceSettings.amount(s: TrackingState, title: String, key: String, unit: String, default: Int,
        range: IntRange, step: Int = 1) {
        val value = s.number(key, default)
        settingRow(title, "$value $unit") {
            val input = EditText(host).apply {
                inputType = InputType.TYPE_CLASS_NUMBER
                setText(value.toString())
                selectAll()
            }
            val dialog = MaterialAlertDialogBuilder(host).setTitle(title)
                .setMessage("${range.first}–${range.last} $unit" + if (step > 1) " in steps of $step" else "")
                .setView(input).setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok, null).show().inControls(host)
            dialog.getButton(-1).setOnClickListener {
                val n = input.text.toString().toIntOrNull()
                if (n == null || n !in range || n % step != 0) {
                    input.error = "Choose a value within the range"
                } else if (s.current) {
                    s.prefs.edit { putInt(key, n) }
                    dialog.dismiss()
                    changed(s)
                }
            }
        }
    }

    private fun DeviceSettings.choices(s: TrackingState, key: String, entries: Map<String, String>) {
        val selected = s.ids(key)
        for ((id, label) in entries + (selected - entries.keys).associateWith { "$it (unavailable)" }) {
            sensorSwitch(label, id in selected, id) {
                if (!s.current) return@sensorSwitch
                s.prefs.edit { putStringSet(key, if (id in selected) selected - id else selected + id) }
                changed(s)
            }
        }
    }

    fun rows(page: DeviceSettings) = with(page) {
        val s = state() ?: return@with
        if (s.owner) toggle(s, "Device Recovery", "recovery", detail =
            "Let this home request a precise fix or timed tracking even when regular sharing is off. Requires Android location access.")
        if (s.regular || s.recovery) {
            if (!LocationSharing.permitted(host) || !s.precise || !LocationSharing.background(host))
                settingRow("Review location access", detail = "Choose precise and allow all the time for background operation.", action = permissions)
            if (s.regular && !s.recovery) toggle(s, "Remote location controls", "remote",
                detail = if (Product.kiosk)
                    "Allow this home to request fixes, manage timed Live Tracking and change its update interval."
                else "Allow this home to request fixes, manage timed Live Tracking, change its update interval and turn configured high accuracy triggers on or off.")
            if (s.authorized && (s.recovery || s.flag("remote")) && !AlertOptions(host).permitted())
                settingRow("Allow notifications for remote access", action = permissions)
            if (!Product.kiosk && s.regular) {
                toggle(s, "Zone Name Only", "zoneOnly", detail =
                    "Share zone membership without coordinates or street address. Turn off to share exact locations.")
                sensorGroup("Location sources", "") { sources() }
                sensorGroup("High accuracy", if (s.flag("automatic")) "Automatic" else "Off") { accuracy() }
            }
            if (s.authorized) {
                sensorSwitch("Live Tracking", "Live Tracking" in Tracking.active(s),
                    "Use high accuracy for ${s.minutes} minutes. Automatic triggers continue after expiration.") {
                    if (!s.precise) permissions() else {
                        Tracking.manual(s, "Live Tracking" !in Tracking.active(s))
                        host.window.decorView.postDelayed({ refresh() }, 500)
                    }
                }
                amount(s, "Live Tracking duration", "minutes", "min", 30, 5..360, 5)
                if (Product.kiosk) amount(s, "High accuracy interval", "interval", "s", 5, 5..86400)
                if (s.flag("single", true)) settingRow("Request location") {
                    Tracking.scope.launch(Dispatchers.IO) { LocationSharing.single(s, false, true) }
                }
            }
        }
        diagnosticLink(page)
    }

    fun diagnosticLink(page: DeviceSettings) {
        if (state() != null) page.sensorGroup("Location Diagnostics", "") { diagnostics() }
    }

    private fun DeviceSettings.sources() {
        val s = state() ?: return
        toggle(s, "Background Location", "background", true, "Balanced power and accuracy while the device is moving.")
        amount(s, "Background accuracy limit", "backgroundAccuracy", "m", 200, 1..100000)
        toggle(s, "Location Zone", "zones", true, "Monitor the zone boundaries defined by this home.")
        amount(s, "Zone accuracy limit", "zoneAccuracy", "m", 200, 1..100000)
        toggle(s, "Single Accurate Location", "single", true, "Retry imprecise crossings and allow fresh location requests.")
        amount(s, "Single fix accuracy limit", "singleAccuracy", "m", 200, 1..100000)
        amount(s, "Minimum time between requests", "minimumTime", "s", 60, 0..86400)
        toggle(s, "Include location in sensor updates", "includeSensor")
        if (!s.zoneOnly) {
            amount(s, "Street address accuracy limit", "geocodeAccuracy", "m", 200, 1..100000)
            toggle(s, "Sync street address with location", "syncAddress", detail =
                "Uses the selected Geocoded location sensor on a secure connection. Address lookups may use the network.")
        }
    }

    private fun DeviceSettings.accuracy() {
        val s = state() ?: return
        toggle(s, "Automatic high accuracy", "automatic", detail =
            "Choose a zone or Bluetooth device to trigger precise tracking. With no triggers, use timed Live Tracking.")
        amount(s, "High accuracy interval", "interval", "s", 5, 5..86400)
        if (s.zonesEnabled) {
            amount(s, "Zone trigger range", "range", "m", 300, 0..100000)
            sensorGroup("Selected zones", s.ids("zoneTriggers").size.toString()) {
                val active = state() ?: return@sensorGroup
                status { "A positive range activates GPS just outside a zone. Zero keeps it active inside. Zones sync from Home Assistant." }
                choices(active, "zoneTriggers", active.places.associate { it.id to it.name })
            }
        }
        sensorGroup("Bluetooth devices", s.ids("devices").size.toString()) {
            val active = state() ?: return@sensorGroup
            if (Build.VERSION.SDK_INT >= 31 && host.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) !=
                PackageManager.PERMISSION_GRANTED) settingRow("Allow nearby devices") {
                nearby.launch(Manifest.permission.BLUETOOTH_CONNECT)
            } else {
                val devices = PersonalLocation.paired(host)
                if (devices.isEmpty()) status { "No paired Bluetooth devices available." }
                choices(active, "devices", devices)
            }
        }
        if (s.ids("devices").isNotEmpty() && s.ids("zoneTriggers").isNotEmpty())
            toggle(s, "Require both triggers", "both", detail = "Otherwise either trigger starts high accuracy.")
    }

    private fun DeviceSettings.diagnostics() {
        val s = state() ?: return
        status {
            val manager = host.getSystemService(LocationManager::class.java)
            val active = Tracking.active(s)
            val sent = s.prefs.getLong("sent", 0L)
            val unrestricted = host.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(host.packageName)
            buildList {
                add("Location services • " + if (LocationManagerCompat.isLocationEnabled(manager)) "On" else "Off")
                add("Precise permission • " + if (s.precise) "Allowed" else "Off")
                add("Background permission • " + if (LocationSharing.background(host)) "Allowed" else "Off")
                add("Battery optimization • " + if (unrestricted) "Exempt" else "Subject to Android limits")
                add("Home Assistant • " + if (Delivery.connected) "Connected" else "No live connection")
                if (!Product.kiosk) {
                    add("Geofences • ${s.number("fences", 0)} registered")
                    add("Improved zone detection • " + if (s.improved) "On" else "Off")
                    s.prefs.getString("error", null)?.let { add(it) }
                }
                add("High accuracy • " + active.joinToString().ifEmpty { "Off" })
                add("Last sent • " + if (sent == 0L) "Never" else time.format(Instant.ofEpochMilli(sent)) +
                    " · ${s.prefs.getFloat("accuracy", 0f).toInt()} m · ${s.prefs.getString("source", "")}")
            }.joinToString("\n")
        }
        settingRow("Android permissions", action = permissions)
        fun open(action: String) {
            if (locked()) host.note(R.string.stop_first)
            else runCatching { host.startActivity(Intent(action)) }.onFailure { permissions() }
        }
        settingRow("Location services") { open(Settings.ACTION_LOCATION_SOURCE_SETTINGS) }
        settingRow("Battery optimization") { open(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS) }
        toggle(s, "Location history", "history", detail =
            "Keep delivery results on this device for 48 hours. No coordinates or street addresses. Turning off clears the log.")
        if (s.flag("history")) {
            settingRow("Recent updates") { history(s, 0) }
            settingRow("Clear history") { s.history(clear = true); refresh() }
        }
    }

    private fun history(s: TrackingState, page: Int) {
        if (!s.current) return
        val entries = s.history(page = page)
        val message = entries.take(50).joinToString("\n\n") {
            time.format(Instant.parse(it.substringBefore(" · "))) + " · " + it.substringAfter(" · ")
        }
        val dialog = MaterialAlertDialogBuilder(host).setTitle("Location history")
            .setMessage(message.ifBlank { "No recent updates." })
            .setPositiveButton(android.R.string.ok, null)
        if (entries.size > 50) dialog.setNeutralButton("Older") { _, _ -> history(s, page + 1) }
        dialog.show().inControls(host)
    }
}
