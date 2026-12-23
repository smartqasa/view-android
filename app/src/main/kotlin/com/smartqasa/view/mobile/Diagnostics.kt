package com.smartqasa.view.mobile

import android.content.Context
import android.os.BatteryManager
import android.os.PowerManager
import com.smartqasa.view.Configuration
import com.smartqasa.view.Product
import com.smartqasa.view.kiosk.Levels
import com.smartqasa.view.kiosk.Sound
import com.smartqasa.view.BuildConfig
import com.smartqasa.view.updates.Distribution
import com.smartqasa.view.updates.UpdateReport
import java.time.Instant
import org.json.JSONObject

/** Display-only text accepted by older HA isprintable() validators. Never change a network identifier. */
internal fun diagnosticText(value: String): String? {
    val text = StringBuilder()
    var offset = 0
    while (offset < value.length) {
        val point = value.codePointAt(offset)
        offset += Character.charCount(point)
        when {
            Character.isSpaceChar(point) -> text.append(' ')
            Character.isISOControl(point) -> continue
            else -> when (Character.getType(point).toByte()) {
                Character.FORMAT, Character.PRIVATE_USE, Character.SURROGATE, Character.UNASSIGNED -> return null
                else -> text.appendCodePoint(point)
            }
        }
    }
    return text.toString().trim().take(240).dropLastWhile(Char::isHighSurrogate).trimEnd().ifEmpty { null }
}

internal fun diagnosticValue(value: Any?): Any? = when (value) {
    is String -> diagnosticText(value)
    is Number -> value.takeIf { it.toDouble().isFinite() }
    is Boolean -> value
    else -> null
}

/** Some wall-mounted devices have no battery. Never infer that a missing battery is empty. */
internal fun batteryStatus(context: Context): Pair<Int?, Boolean?> {
    val battery = context.getSystemService(BatteryManager::class.java)
    val level = runCatching { battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) }
        .getOrNull()?.takeIf { it in 0..100 }
    return level to level?.let { runCatching { battery.isCharging }.getOrNull() }
}

/** Phone extras are included only for explicit selections and negotiated support. */
internal data class Status(
    val battery: Int?, val charging: Boolean?, val interactive: Boolean, val kiosk: Boolean,
    val levels: Map<Sound, Int> = emptyMap(),
    val display: DisplayReport? = null,
    val updates: UpdateReport? = null,
    val installed: String? = null,
    val capture: Boolean = false,
    val maintenance: Boolean = false,
    val protection: Boolean? = null,
    val remoteProtection: Boolean = false,
    val phoneSensors: Map<String, Any?>? = null,
) {
    data class DisplayReport(val brightness: Int, val awake: Boolean,
        val recovery: Boolean, val state: String)
    fun fields(): JSONObject = JSONObject().apply {
        put("last_check_in", Instant.now().toString())
        put("display_mode", if (kiosk) "Kiosk" else "Phone")
        battery?.takeIf { it in 0..100 }?.let { put("battery_level", it) }
        charging?.let { put("charging", it) }
        put("interactive", interactive)
        if (!kiosk && phoneSensors != null) {
            put("phone_sensors_v2", true)
            // Empty means this phone supports the picker with no optional readings selected.
            put("phone_sensors", JSONObject().apply {
                for ((key, value) in phoneSensors) {
                    put(key, diagnosticValue(value) ?: JSONObject.NULL)
                }
            })
        } else if (kiosk) {
            put("dashboard_capture", capture)
            put("view_remote_maintenance", maintenance)
        }
        installed?.let { put("view_installed", it) }
        if (!kiosk) return@apply
        protection?.let {
            put("kiosk_protection", it)
            put("view_remote_kiosk_protection", remoteProtection)
        }
        updates?.let {
            put("view_latest", it.latest)
            put("view_available", it.available)
            put("view_channel", it.channel)
            put("view_overnight", it.automatic)
            put("view_remote_updates", it.remote)
            put("view_update_status", it.status)
        }
        for ((sound, percent) in levels) put("volume_" + sound.name.lowercase(), percent)
        display?.let {
            put("brightness", it.brightness)
            put("keep_awake", it.awake)
            put("browser_recovery", it.recovery)
            put("screen_content", it.state)
        }
    }

    companion object {
        fun read(context: Context, saved: Configuration, content: String,
            supportsPhoneSensors: Boolean = false, brightness: Int = saved.display.brightness): Status {
            val (level, charging) = batteryStatus(context)
            val mode = saved.display
            val prefs = context.getSharedPreferences("tablet", Context.MODE_PRIVATE)
            val levels = Levels(context)
            val audio = if (mode.kiosk && saved.remoteAudio) Sound.entries.mapNotNull { sound ->
                levels.read(sound)?.let { sound to it.percent }
            }.toMap() else emptyMap()
            val screen = if (mode.kiosk && saved.remoteDisplay) DisplayReport(brightness,
                mode.keepAwake, prefs.getBoolean("recovery", false), content) else null
            val phone = if (supportsPhoneSensors && saved.reports && saved.registered &&
                !Product.kiosk && !mode.kiosk) {
                val selected = saved.phoneSensors
                val readings = PhoneSensors.read(context, selected)
                selected.associateWith { readings[it] }
            } else null
            return Status(level, charging,
                context.getSystemService(PowerManager::class.java).isInteractive, mode.kiosk, audio, screen,
                Distribution.report(context, saved),
                BuildConfig.VERSION_NAME, saved.capture, saved.commands && saved.deliveryEnabled,
                phoneSensors = phone)
        }
    }
}
