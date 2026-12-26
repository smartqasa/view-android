package com.smartqasa.view.kiosk

import com.smartqasa.view.mobile.Outcome
import org.json.JSONArray
import org.json.JSONObject

/** A deliberately small subset of View's local sound controls. */
internal sealed interface PortalVolume {
    data object Read : PortalVolume
    data class SetLevel(val sound: Sound, val percent: Int) : PortalVolume
    data class SetMute(val sound: Sound, val muted: Boolean) : PortalVolume

    companion object {
        const val GET = "smartqasa/volume/get"
        const val SET = "smartqasa/volume/set"
        private val channels = mapOf(
            "media" to Sound.MEDIA,
            "notification" to Sound.NOTIFICATION,
            "alarm" to Sound.ALARM,
            "system" to Sound.SYSTEM,
        )

        fun parse(message: JSONObject): PortalVolume? {
            if (message.opt("type") == GET) return Read.takeIf { message.length() == 2 }
            if (message.opt("type") != SET || message.length() != 3) return null
            val payload = message.optJSONObject("payload") ?: return null
            if (payload.length() != 2) return null
            val sound = channels[payload.opt("channel") as? String ?: return null] ?: return null
            val percent = payload.opt("value")
            val muted = payload.opt("muted")
            return when {
                percent is Int && percent in 0..100 -> SetLevel(sound, percent)
                muted is Boolean -> SetMute(sound, muted)
                else -> null
            }
        }

        fun execute(action: PortalVolume, levels: Levels): JSONObject? {
            val changed = when (action) {
                Read -> null
                is SetLevel -> {
                    if (action.sound !in channels.values || levels.apply(action.sound, action.percent) != Outcome.APPLIED)
                        return null
                    action.sound
                }
                is SetMute -> {
                    if (action.sound !in channels.values || !levels.mute(action.sound, action.muted)) return null
                    action.sound
                }
            }
            // Some Android devices link streams. Always return actual indices after a change.
            val result = JSONArray()
            for ((name, sound) in channels) {
                val level = levels.read(sound)
                if (level == null) {
                    if (sound == changed) return null
                    continue
                }
                result.put(JSONObject().put("channel", name)
                    .put("minimum", level.minimum).put("maximum", level.maximum).put("current", level.current)
                    .put("muted", levels.muted(sound) ?: JSONObject.NULL)
                    .put("restricted", runCatching { levels.restricted(sound) }.getOrDefault(true)))
            }
            if (result.length() == 0) return null
            return JSONObject().put("channels", result)
        }
    }
}
