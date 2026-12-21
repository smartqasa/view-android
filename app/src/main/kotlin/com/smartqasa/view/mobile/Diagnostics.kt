package com.smartqasa.view.mobile

import android.content.Context
import android.os.BatteryManager
import android.os.PowerManager
import com.smartqasa.view.Configuration
import com.smartqasa.view.kiosk.Levels
import com.smartqasa.view.kiosk.Sound
import com.smartqasa.view.kiosk.saverMinutes
import com.smartqasa.view.BuildConfig
import com.smartqasa.view.updates.UpdateLog
import com.smartqasa.view.updates.UpdateReport
import com.smartqasa.view.updates.Updates
import java.time.Instant
import org.json.JSONArray
import org.json.JSONObject

/** No network identifiers, location, microphone data, addresses or personal identifiers. */
internal class Diagnostics(private val send: (String, Any) -> JSONObject) {
    private val registered = mutableSetOf<String>()

    fun report(status: Status) {
        val entities = send("get_config", JSONObject()).optJSONObject("entities") ?: return
        val batch = JSONArray()
        for (sensor in status.sensors()) {
            val id = sensor.getString("unique_id")
            if (entities.optJSONObject(id)?.optBoolean("disabled") == true) continue
            if (entities.has(id)) registered.add(id)
            if (id !in registered) {
                if (!send("register_sensor", sensor).optBoolean("success")) continue
                registered.add(id)
            }
            batch.put(JSONObject().put("type", sensor.getString("type"))
                .put("unique_id", id).put("state", sensor.get("state")))
        }
        if (batch.length() == 0) return
        val result = send("update_sensor_states", batch)
        for (i in 0 until batch.length()) {
            val id = batch.getJSONObject(i).getString("unique_id")
            val item = result.optJSONObject(id) ?: continue
            if (!item.optBoolean("success")) registered.remove(id)
        }
    }
}

internal data class Status(
    val battery: Int?, val charging: Boolean?, val interactive: Boolean, val kiosk: Boolean,
    val levels: Map<Sound, Int> = emptyMap(),
    val display: DisplayReport? = null,
    val updates: UpdateReport? = null,
    val installed: String? = null,
    val capture: Boolean = false,
    val maintenance: Boolean = false,
) {
    data class DisplayReport(val brightness: Int, val awake: Boolean, val minutes: Int,
        val recovery: Boolean, val state: String)
    fun sensors(): List<JSONObject> = buildList {
        fun addSensor(id: String, name: String, state: Any, kind: String? = null): JSONObject {
            val item = JSONObject().put("unique_id", id).put("name", name).put("state", state)
                .put("type", if (state is Boolean) "binary_sensor" else "sensor")
                .put("device_class", kind).put("entity_category", "diagnostic")
            add(item)
            return item
        }
        battery?.takeIf { it in 0..100 }?.let {
            addSensor("battery_level", "Battery level", it, "battery")
                .put("unit_of_measurement", "%").put("state_class", "measurement")
        }
        charging?.let { addSensor("charging", "Charging", it, "battery_charging") }
        addSensor("interactive", "Screen interactive", interactive)
        addSensor("display_mode", "Display mode", if (kiosk) "Kiosk" else "Phone")
        addSensor("last_check_in", "Last check-in", Instant.now().toString(), "timestamp")
        addSensor("dashboard_capture", "Dashboard capture", kiosk && capture)
        addSensor("view_remote_maintenance", "View remote maintenance", kiosk && maintenance)
        installed?.let { addSensor("view_installed", "View installed version", it) }
        updates?.let {
            addSensor("view_latest", "View latest version", it.latest)
            addSensor("view_available", "View update available", it.available, "update")
            addSensor("view_channel", "View update channel", it.channel)
            addSensor("view_overnight", "View automatic updates", it.automatic)
            addSensor("view_remote_updates", "View remote updates", it.remote)
            addSensor("view_update_status", "View update status", it.status)
        }
        for ((sound, percent) in levels) {
            val name = sound.name.lowercase().replaceFirstChar { it.uppercase() }
            addSensor("volume_" + sound.name.lowercase(), "$name volume", percent)
                .put("unit_of_measurement", "%")
        }
        display?.let {
            addSensor("brightness", "View brightness", it.brightness).put("unit_of_measurement", "%")
            addSensor("keep_awake", "Keep awake", it.awake)
            addSensor("saver_minutes", "Screensaver delay", it.minutes).put("unit_of_measurement", "min")
            addSensor("browser_recovery", "Browser recovery", it.recovery)
            addSensor("screen_content", "Display state", it.state)
        }
    }

    companion object {
        fun read(context: Context, saved: Configuration, content: String): Status {
            val battery = context.getSystemService(BatteryManager::class.java)
            val level = runCatching { battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) }
                .getOrNull()?.takeIf { it in 0..100 }
            val mode = saved.display
            val prefs = context.getSharedPreferences("tablet", Context.MODE_PRIVATE)
            val levels = Levels(context)
            val audio = if (mode.kiosk && saved.remoteAudio) Sound.entries.mapNotNull { sound ->
                levels.read(sound)?.let { sound to it.percent }
            }.toMap() else emptyMap()
            val screen = if (mode.kiosk && saved.remoteDisplay) DisplayReport(mode.brightness,
                mode.keepAwake, prefs.saverMinutes, prefs.getBoolean("recovery", false), content) else null
            return Status(level, level?.let { runCatching { battery.isCharging }.getOrNull() },
                context.getSystemService(PowerManager::class.java).isInteractive, mode.kiosk, audio, screen,
                if (Updates.supported(context, saved)) UpdateLog(context).report(saved) else null,
                BuildConfig.VERSION_NAME, saved.capture, saved.commands && saved.deliveryEnabled)
        }
    }
}
