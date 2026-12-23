package com.smartqasa.view.assist

import android.content.Context
import androidx.core.content.edit
import com.smartqasa.view.Configuration
import java.security.MessageDigest
import org.json.JSONObject

/** A single local preference record. No voice, conversation ID or transcript is stored. */
internal data class AssistOptions(
    val pipeline: Pipeline.Choice? = null,
    val typeFirst: Boolean = false,
    val speak: Boolean = true,
    val area: Boolean = false,
) {
    fun save(context: Context, home: Configuration) {
        val scope = scope(home) ?: return
        val state = JSONObject().put("scope", scope).put("type", typeFirst)
            .put("speak", speak).put("area", area)
        pipeline?.let { state.put("id", it.id).put("name", it.name) }
        context.getSharedPreferences("view", Context.MODE_PRIVATE).edit {
            putString(KEY, state.toString())
        }
    }

    companion object {
        private const val KEY = "assist_options"

        // A signed-in dashboard can use Assist without registering as a View device.
        // Bind that case to its login without persisting another copy of the credential.
        private fun scope(home: Configuration): String? {
            val login = home.credential?.takeIf { it.isNotBlank() } ?: return null
            val identity = home.installId?.let { "device:$it" } ?: "account:$login"
            return MessageDigest.getInstance("SHA-256")
                .digest((home.dashboard.origin + "\u0000" + identity).toByteArray())
                .joinToString("") { "%02x".format(it) }
        }

        fun read(context: Context, home: Configuration): AssistOptions {
            val defaults = AssistOptions(area = home.registered && home.display.kiosk)
            val scope = scope(home) ?: return defaults
            val raw = context.getSharedPreferences("view", Context.MODE_PRIVATE)
                .getString(KEY, null) ?: return defaults
            val state = runCatching { JSONObject(raw) }.getOrNull() ?: return defaults
            if (state.opt("scope") != scope) return defaults
            return AssistOptions(Pipeline.choice(state), state.optBoolean("type"),
                state.optBoolean("speak", true), home.registered && state.optBoolean("area", defaults.area))
        }
    }
}
