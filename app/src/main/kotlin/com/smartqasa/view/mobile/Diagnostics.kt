package com.smartqasa.view.mobile

import android.content.Context
import android.os.BatteryManager
import android.os.PowerManager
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
) {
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
    }

    companion object {
        fun read(context: Context, kiosk: Boolean): Status {
            val battery = context.getSystemService(BatteryManager::class.java)
            val level = runCatching { battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) }
                .getOrNull()?.takeIf { it in 0..100 }
            return Status(level, level?.let { runCatching { battery.isCharging }.getOrNull() },
                context.getSystemService(PowerManager::class.java).isInteractive, kiosk)
        }
    }
}
