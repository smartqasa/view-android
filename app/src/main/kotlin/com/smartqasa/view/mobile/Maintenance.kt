package com.smartqasa.view.mobile

import android.app.admin.DeviceAdminReceiver
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.SharedPreferences
import org.json.JSONObject

/** No enrollment flow. This receiver is useful only when an administrator has provisioned View. */
class ViewAdmin : DeviceAdminReceiver()

internal class ManagedDevice(private val context: Context) {
    private val manager = context.getSystemService(DevicePolicyManager::class.java)
    private val admin = ComponentName(context, ViewAdmin::class.java)
    fun canReboot() = manager != null && manager.isDeviceOwnerApp(context.packageName) && manager.isAdminActive(admin)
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

internal enum class Command { RESTART, CLEAR_CACHE, REBOOT }
internal enum class Outcome { REQUESTED, CLEARED, UNSUPPORTED, DENIED, BUSY, FAILED }
internal class Request(val command: Command, val id: String)

/** A push confirmation is a receipt, never evidence that a reboot completed. */
internal class Gate(private val prefs: SharedPreferences) {
    @Synchronized
    fun accept(event: JSONObject, now: Long): Request? {
        if (event.optString("message") != "view_maintenance") return null
        val data = event.optJSONObject("data") ?: return null
        if (data.keys().asSequence().toSet() != setOf("command", "request_id", "issued_at")) return null
        val command = Command.entries.firstOrNull { it.name.lowercase() == data.optString("command") } ?: return null
        val id = data.optString("request_id")
        if (!id.matches(Regex("[a-zA-Z0-9_-]{8,80}"))) return null
        val issued = data.optLong("issued_at", 0)
        if (issued !in (now - 60)..(now + 10)) return null
        val seen = prefs.getString("recent", null).orEmpty().split(',')
        if (id in seen || now - prefs.getLong("last", 0) < 10) return null
        if (command == Command.REBOOT && now - prefs.getLong("reboot", 0) < 300) return null
        val next = (seen + id).takeLast(64).joinToString(",")
        // Record before the action so a restart cannot replay it. Only one receiver is active.
        val edit = prefs.edit().putLong("last", now).putString("recent", next)
        if (command == Command.REBOOT) edit.putLong("reboot", now)
        return if (edit.commit()) Request(command, id) else null
    }
}
