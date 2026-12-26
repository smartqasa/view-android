package com.smartqasa.view.kiosk

import org.json.JSONObject

/** Portal schedules events. View owns only playback for a single foreground document. */
internal interface PortalClock {
    fun play(token: String, kind: String, volume: Int): Boolean
    fun stop(token: String? = null)

    sealed interface Action { val token: String }
    data class Play(override val token: String, val kind: String, val volume: Int) : Action
    data class Stop(override val token: String) : Action

    companion object {
        const val PLAY = "smartqasa/clock/play"
        const val STOP = "smartqasa/clock/stop"
        private val validToken = Regex("[A-Za-z0-9-]{1,64}")

        fun parse(message: JSONObject): Action? {
            if (message.length() != 3) return null
            val payload = message.optJSONObject("payload") ?: return null
            val token = payload.opt("token") as? String ?: return null
            if (!validToken.matches(token)) return null
            if (message.opt("type") == STOP) return Stop(token).takeIf { payload.length() == 1 }
            if (message.opt("type") != PLAY || payload.length() != 3) return null
            val kind = payload.opt("kind") as? String ?: return null
            val volume = payload.opt("volume") as? Int ?: return null
            if ((kind != "timer" && kind != "alarm") || volume !in 0..100) return null
            return Play(token, kind, volume)
        }
    }
}
