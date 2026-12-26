package com.smartqasa.view.kiosk

import org.json.JSONObject

/** One snapshot from the signed-in local panel. Null means leave View's setting alone. */
internal data class PortalBrightness(val phase: String, val level: Int?, val saver: Int?) {
    fun sameTarget(other: PortalBrightness?) = level != null && level == other?.level && phase == other.phase

    companion object {
        fun read(data: JSONObject): PortalBrightness? {
            val phase = data.opt("phase") as? String ?: return null
            if (phase.length > 512) return null
            for (key in listOf("level", "saver")) {
                val value = data.opt(key)
                if (value !== JSONObject.NULL && (value !is Int || value !in 0..100)) return null
            }
            val level = data.opt("level") as? Int
            val saver = data.opt("saver") as? Int
            if (level != null && phase.isBlank() || level == null && saver == null) return null
            return PortalBrightness(phase, level, saver)
        }
    }
}
