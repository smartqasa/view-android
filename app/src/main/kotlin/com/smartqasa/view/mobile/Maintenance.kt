package com.smartqasa.view.mobile

import android.app.admin.DeviceAdminReceiver
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.SharedPreferences
import com.smartqasa.view.Configuration
import com.smartqasa.view.kiosk.Sound
import org.json.JSONObject

/** Android assigns this receiver during managed setup. View never claims ownership itself. */
class ViewAdmin : DeviceAdminReceiver()

internal class ManagedDevice(private val context: Context) {
    private val manager = context.getSystemService(DevicePolicyManager::class.java)
    private val admin = ComponentName(context, ViewAdmin::class.java)
    fun isOwner() = manager != null && manager.isDeviceOwnerApp(context.packageName) && manager.isAdminActive(admin)
    fun canReboot() = isOwner()
    fun requestReboot(): Outcome {
        if (!canReboot()) return Outcome.UNSUPPORTED
        return try {
            manager.reboot(admin)
            Outcome.REQUESTED
        } catch (_: SecurityException) {
            Outcome.DENIED
        } catch (_: IllegalStateException) {
            Outcome.BUSY
        } catch (_: RuntimeException) {
            Outcome.FAILED
        }
    }
}

internal enum class Command {
    RESTART, CLEAR_CACHE, REBOOT, SCREEN_ON, SCREEN_OFF, SCREENSAVER, BRIGHTNESS, VOLUME,
    KEEP_AWAKE, SAVER_MINUTES, BROWSER_RECOVERY,
    CHECK_UPDATE, UPDATE_VIEW, CHANNEL_STABLE, CHANNEL_BETA, OVERNIGHT_ON, OVERNIGHT_OFF
}
internal enum class Outcome { REQUESTED, CLEARED, APPLIED, UNSUPPORTED, DENIED, BUSY, FAILED }
internal data class Request(val command: Command, val id: String, val value: Int? = null,
    val channel: Sound? = null, val steps: Boolean = false) {
    fun allowed(config: Configuration) = when (command) {
        Command.RESTART, Command.CLEAR_CACHE, Command.REBOOT -> config.commands
        Command.CHECK_UPDATE, Command.UPDATE_VIEW, Command.CHANNEL_STABLE, Command.CHANNEL_BETA,
        Command.OVERNIGHT_ON, Command.OVERNIGHT_OFF -> config.display.kiosk && config.remoteUpdates
        Command.VOLUME -> config.remoteAudio
        else -> config.display.kiosk && config.remoteDisplay
    }
}

/** A push confirmation is a receipt, never evidence that a reboot completed. */
internal class Gate(private val prefs: SharedPreferences) {
    // Companion uses native volume steps. Correlate only with the confirmed local push receipt.
    private fun volume(event: JSONObject, now: Long): JSONObject? {
        val data = event.optJSONObject("data") ?: return null
        val receipt = event.optString("hass_confirm_id")
        if (!receipt.matches(Regex("[a-fA-F0-9]{32}"))) return null
        val stream = data.optString("media_stream")
        if (!stream.endsWith("_stream")) return null
        val channel = if (stream == "music_stream") "media" else stream.removeSuffix("_stream")
        if (data.keys().asSequence().any { it !in setOf("command", "media_stream", "priority", "ttl") }) return null
        return JSONObject().put("command", "volume").put("channel", channel)
            .put("value", data.opt("command")).put("request_id", receipt).put("issued_at", now)
    }

    @Synchronized
    fun accept(event: JSONObject, now: Long, config: Configuration? = null): Request? {
        val steps = event.optString("message") == "command_volume_level"
        val data = when {
            steps -> volume(event, now)
            event.optString("message") == "view_maintenance" -> event.optJSONObject("data")
            else -> null
        } ?: return null
        val command = Command.entries.firstOrNull { it.name.lowercase() == data.optString("command") } ?: return null
        val fields = mutableSetOf("command", "request_id", "issued_at")
        val value = if (command in setOf(Command.VOLUME, Command.BRIGHTNESS, Command.SAVER_MINUTES,
                Command.KEEP_AWAKE, Command.BROWSER_RECOVERY)) {
            fields.add("value")
            val raw = data.opt("value")
            if (raw !is Int && raw !is String) return null
            raw.toString().takeIf { it.matches(Regex("0|[1-9][0-9]?|100")) }?.toInt() ?: return null
        } else null
        if (command == Command.SAVER_MINUTES && value !in setOf(0, 1, 2, 5, 10, 15, 30, 60)) return null
        if ((command == Command.KEEP_AWAKE || command == Command.BROWSER_RECOVERY) && value !in setOf(0, 1))
            return null
        val channel = if (command == Command.VOLUME) {
            fields.add("channel")
            Sound.entries.firstOrNull { it.name.lowercase() == data.optString("channel") } ?: return null
        } else null
        if (data.keys().asSequence().toSet() != fields) return null
        val id = data.optString("request_id")
        if (!id.matches(Regex("[a-zA-Z0-9_-]{8,80}"))) return null
        val issued = data.optLong("issued_at", 0)
        if (issued !in (now - 60)..(now + 10)) return null
        val seen = prefs.getString("recent", null).orEmpty().split(',')
        val request = Request(command, id, value, channel, steps)
        if (config != null && !request.allowed(config)) return null
        val setting = command !in setOf(Command.RESTART, Command.CLEAR_CACHE, Command.REBOOT)
        val update = command == Command.UPDATE_VIEW || command == Command.CHECK_UPDATE
        val key = if (setting) "level:" + (channel?.name ?: command.name) else "last"
        if (update && now - prefs.getLong(key, 0) < 30) return null
        if (id in seen || now - prefs.getLong(key, 0) < (if (setting) 2 else 10)) return null
        if (command == Command.REBOOT && now - prefs.getLong("reboot", 0) < 300) return null
        val next = (seen + id).takeLast(640).joinToString(",")
        // Record before the action so a restart cannot replay it. Only one receiver is active.
        val edit = prefs.edit().putLong(key, now).putString("recent", next)
        if (command == Command.REBOOT) edit.putLong("reboot", now)
        return if (edit.commit()) request else null
    }
}
