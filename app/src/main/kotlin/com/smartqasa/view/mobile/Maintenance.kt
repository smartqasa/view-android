package com.smartqasa.view.mobile

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import com.smartqasa.view.Configuration
import com.smartqasa.view.kiosk.Sound
import org.json.JSONObject

internal class ManagedDevice(private val context: Context) {
    private val manager = context.getSystemService(DevicePolicyManager::class.java)
    private val admin = ComponentName(context, "com.smartqasa.view.mobile.ViewAdmin")
    fun isOwner() = com.smartqasa.view.Product.managed && manager != null && manager.isDeviceOwnerApp(context.packageName) && manager.isAdminActive(admin)
    fun canUpdateView() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && isOwner()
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
    RESTART, CLEAR_CACHE, REBOOT, SCREEN_ON, SCREEN_OFF, BRIGHTNESS, VOLUME,
    KEEP_AWAKE, BROWSER_RECOVERY,
    CHECK_UPDATE, UPDATE_VIEW, CHANNEL_STABLE, CHANNEL_BETA, OVERNIGHT_ON, OVERNIGHT_OFF
}
internal enum class Outcome { REQUESTED, CLEARED, APPLIED, UNSUPPORTED, DENIED, BUSY, FAILED }
internal data class Request(val command: Command, val id: String, val value: Int? = null,
    val channel: Sound? = null, val volumeSteps: Boolean = false) {
    fun allowed(config: Configuration) = config.display.kiosk && when (command) {
        Command.RESTART, Command.CLEAR_CACHE -> config.commands
        Command.REBOOT -> config.remoteReboot
        Command.CHECK_UPDATE, Command.UPDATE_VIEW, Command.CHANNEL_STABLE, Command.CHANNEL_BETA,
        Command.OVERNIGHT_ON, Command.OVERNIGHT_OFF -> config.remoteUpdates
        Command.VOLUME -> config.remoteAudio
        else -> config.remoteDisplay
    }
}

/** A push confirmation is a receipt, never evidence that a reboot completed. */
internal class Gate(private val prefs: SharedPreferences) {
    @Synchronized
    fun accept(event: JSONObject, now: Long, config: Configuration? = null): Request? {
        if (event.opt("kind") != "command" || event.opt("message") != "view_maintenance") return null
        val data = event.optJSONObject("data") ?: return null
        val command = Command.entries.firstOrNull { it.name.lowercase() == data.optString("command") } ?: return null
        val fields = mutableSetOf("command", "request_id", "issued_at")
        val value = if (command in setOf(Command.VOLUME, Command.BRIGHTNESS,
                Command.KEEP_AWAKE, Command.BROWSER_RECOVERY)) {
            fields.add("value")
            val raw = data.opt("value")
            if (raw !is Int && raw !is String) return null
            raw.toString().takeIf { it.matches(Regex("0|[1-9][0-9]?|100")) }?.toInt() ?: return null
        } else null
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
        val request = Request(command, id, value, channel)
        if (config != null && !request.allowed(config)) return null
        return claim(request, now)
    }

    /** Both the native controls and Companion aliases share one replay and rate limit journal. */
    @Synchronized
    fun acceptNotification(request: Request, now: Long, config: Configuration): Request? {
        if (!request.id.matches(Regex("[0-9a-f]{32}")) || !request.allowed(config)) return null
        when (request.command) {
            Command.SCREEN_ON -> if (request.value != null && request.value != 1) return null
            Command.BRIGHTNESS -> if (request.value !in 1..100) return null
            Command.VOLUME -> if (!request.volumeSteps || request.channel == null || (request.value ?: -1) < 0) return null
            else -> return null
        }
        return claim(request, now)
    }

    private fun claim(request: Request, now: Long): Request? {
        val (command, id, _, channel) = request
        val seen = prefs.getString("recent", null).orEmpty().split(',')
        val setting = command !in setOf(Command.RESTART, Command.CLEAR_CACHE, Command.REBOOT)
        val update = command == Command.UPDATE_VIEW || command == Command.CHECK_UPDATE
        val key = if (setting) "level:" + (channel?.name ?: command.name) else "last"
        if (update && now - prefs.getLong(key, 0) < 30) return null
        if (id in seen) return null
        // Rapid slider and switch changes must keep their final value. Replays still fail above.
        val immediate = when (command) {
            Command.BRIGHTNESS, Command.VOLUME, Command.KEEP_AWAKE, Command.BROWSER_RECOVERY,
            Command.OVERNIGHT_ON, Command.OVERNIGHT_OFF -> true
            else -> false
        }
        if (!immediate && now - prefs.getLong(key, 0) < (if (setting) 2 else 10)) return null
        if (command == Command.REBOOT && now - prefs.getLong("reboot", 0) < 300) return null
        val next = (seen + id).takeLast(640).joinToString(",")
        // Record before the action so a restart cannot replay it. Only one receiver is active.
        val edit = prefs.edit().putLong(key, now).putString("recent", next)
        if (command == Command.REBOOT) edit.putLong("reboot", now)
        return if (edit.commit()) request else null
    }
}
