package com.smartqasa.view.mobile

import android.content.SharedPreferences
import com.smartqasa.view.Configuration
import com.smartqasa.view.Product
import java.time.Instant
import org.json.JSONObject

/** A short-lived display request. Portal resolves entity IDs in its own authenticated HA session. */
internal class CameraPopup private constructor(
    val id: String,
    private val receipt: String,
    val issued: Long,
    val camera: String,
    val duration: Int,
    val wake: Boolean,
    private val fullscreen: Boolean,
    private val lock: String?,
) {
    fun detail(): JSONObject = JSONObject().put("camera", camera).put("duration", duration)
        .put("wake", wake).put("fullscreen", fullscreen).put("request_id", id)
        .apply { if (lock != null) put("lock", lock) }

    fun fresh(now: Long = Instant.now().epochSecond) = issued in (now - 30)..(now + 2)

    @android.annotation.SuppressLint("UseKtx") // Fail closed unless the replay record is durable.
    fun consume(prefs: SharedPreferences, now: Long = Instant.now().epochSecond): Boolean =
        synchronized(CameraPopup::class.java) {
            if (!fresh(now)) return@synchronized false
            // Retain both IDs across reconnects and restarts, never the camera or lock.
            val active = prefs.getStringSet(KEY, emptySet()).orEmpty().filterTo(mutableSetOf()) {
                (it.substringBefore(':').toLongOrNull() ?: 0) >= now - 30
            }
            if (active.size >= 128 || active.any {
                it.substringAfter(':').substringBefore(':') == id || it.substringAfterLast(':') == receipt
            }) return@synchronized false
            active.add("$issued:$id:$receipt")
            prefs.edit().putStringSet(KEY, active).commit()
        }

    companion object {
        const val FEATURE = "camera_popup_v1"
        const val MESSAGE = "view_camera"
        private const val KEY = "camera_popup_requests"
        private val hex = Regex("[a-f0-9]{32}")
        private val objectId = Regex("[a-z0-9]+(?:_[a-z0-9]+)*")

        fun allowed(home: Configuration) = Product.kiosk && home.display.kiosk && home.deliveryEnabled &&
            home.reports && home.remoteDisplay

        private fun entity(value: Any?, domain: String): String? = (value as? String)?.takeIf {
            it.length <= 255 && it.startsWith("$domain.") && objectId.matches(it.substringAfter('.'))
        }

        fun validCamera(value: String) = entity(value, "camera") != null

        fun parse(event: JSONObject, now: Long = Instant.now().epochSecond): CameraPopup? {
            if (event.opt("kind") != "command" || event.opt("message") != MESSAGE) return null
            val data = event.optJSONObject("data") ?: return null
            if (data.length() != (if (data.has("lock")) 7 else 6)) return null
            val receipt = event.opt("hass_confirm_id") as? String ?: return null
            val id = data.opt("request_id") as? String ?: return null
            if (!hex.matches(receipt) || !hex.matches(id)) return null
            val issued = data.opt("issued_at")
            if (issued !is Long && issued !is Int) return null
            val camera = entity(data.opt("camera"), "camera") ?: return null
            val duration = data.opt("duration") as? Int ?: return null
            if (duration !in 5..300) return null
            val wake = data.opt("wake") as? Boolean ?: return null
            val fullscreen = data.opt("fullscreen") as? Boolean ?: return null
            val lock = if (data.has("lock")) entity(data.opt("lock"), "lock") ?: return null else null
            return CameraPopup(id, receipt, (issued as Number).toLong(), camera, duration, wake, fullscreen, lock)
                .takeIf { it.fresh(now) }
        }
    }
}
