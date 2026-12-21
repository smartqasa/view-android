package com.smartqasa.view.mobile

import android.content.SharedPreferences
import java.time.Instant
import org.json.JSONObject

/** This command is deliberately outside Gate's generic maintenance command set. */
internal data class ProtectionCommand(val id: String, val value: Int, val issued: Long) {
    fun valid(now: Long = Instant.now().epochSecond) = issued <= now + 2 && issued > now - 10

    @android.annotation.SuppressLint("UseKtx") // Reject the action if journaling fails.
    fun consume(prefs: SharedPreferences): Boolean = synchronized(ProtectionCommand::class.java) {
        val ids = prefs.getString("protection_requests", "").orEmpty().split(',')
        if (!valid() || id in ids) return@synchronized false
        // Persist a bounded replay window before touching Android policy.
        prefs.edit().putString("protection_requests", (ids + id).takeLast(128).joinToString(",")).commit()
    }

    companion object {
        const val NAME = "kiosk_protection"
        private val hex = Regex("[a-f0-9]{32}")
        fun matches(event: JSONObject) = event.optJSONObject("data")?.opt("command") == NAME

        fun parse(event: JSONObject): ProtectionCommand? {
            if (!matches(event) || event.opt("kind") != "command" ||
                event.opt("message") != "view_maintenance") return null
            val data = event.getJSONObject("data")
            if (data.length() != 4) return null
            val id = data.opt("request_id") as? String ?: return null
            val value = data.opt("value") as? Int ?: return null
            val issued = data.opt("issued_at")
            if (!hex.matches(id) || value !in 0..1 || (issued !is Int && issued !is Long)) return null
            return ProtectionCommand(id, value, (issued as Number).toLong()).takeIf { it.valid() }
        }
    }
}
