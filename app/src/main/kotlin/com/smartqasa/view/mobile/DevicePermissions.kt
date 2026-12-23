package com.smartqasa.view.mobile

import android.content.Context
import android.os.Build
import android.os.SystemClock
import com.smartqasa.view.Configuration
import com.smartqasa.view.ExtraPhoneSensors
import com.smartqasa.view.Product
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject

internal const val PERMISSION_INTERVAL = 240_000L

/** Minimal independent grants for a live 0.3.2 subscription. No device telemetry. */
internal data class DevicePermissions(val finder: Boolean = false, val reboot: Boolean = false) {
    fun fields() = JSONObject().put("finder", finder).put("reboot", reboot)

    companion object {
        fun canReboot(context: Context, home: Configuration) = home.deliveryEnabled && home.display.kiosk &&
            home.reports && home.remoteReboot && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
            ManagedDevice(context).canReboot()

        fun read(context: Context, home: Configuration, foreground: Boolean, service: Boolean): DevicePermissions {
            if (!home.deliveryEnabled) return DevicePermissions()
            val options = AlertOptions(context)
            return DevicePermissions(
                finder = service && options.enabled(home, "find") && options.permitted() && options.audible(),
                reboot = foreground && canReboot(context, home),
            )
        }
    }
}

/** One background subscription. Withdraw interactive authority even if the home
 * can keep the last battery value. Never sample or renew a reading here. */
internal class BackgroundPermissions(private val retention: Boolean) {
    class Resubscribe : Exception()

    private var last: DevicePermissions? = null
    private var next = 0L
    private var sharing = false
    private var retained: Set<String>? = null

    fun fields(current: DevicePermissions, reports: Boolean, now: Long,
        phoneSensors: Set<String>? = null): JSONObject? {
        val grants = current.copy(reboot = false)
        val withdraw = sharing && !reports
        val changed = reports && retained != phoneSensors
        // HA accepts retention only on the first report of an authorized subscription.
        if (retention && changed && last != null) throw Resubscribe()
        sharing = reports
        if (!withdraw && !changed && grants == last && now < next) return null
        val fields = JSONObject().put("permissions", grants.fields())
        if (last == null || withdraw || changed) {
            fields.put("status", JSONObject.NULL)
            if (retention && reports) {
                fields.put("retain_battery", true)
                // Keys only. A change made offline must be able to revoke a previous selection.
                if (phoneSensors != null) fields.put("retain_phone_sensors", JSONArray(phoneSensors.sorted()))
            }
        }
        last = grants
        retained = phoneSensors
        next = now + PERMISSION_INTERVAL
        return fields
    }
}

internal suspend fun PushChannel.backgroundPermissions(context: Context, current: () -> Configuration) {
    val background = BackgroundPermissions(supportsBatteryRetention)
    var prior: String? = null
    while (true) {
        val home = current()
        val grants = DevicePermissions.read(context, home, foreground = false, service = true)
        val selected = if (home.reports && supportsPhoneSensors && !Product.kiosk && !home.display.kiosk) {
            ExtraPhoneSensors.permitted(context, home.phoneSensors)
        } else null
        val latest = current()
        if (!home.sameDelivery(latest) || home.reports != latest.reports || home.phoneSensors != latest.phoneSensors) continue
        val state = TrackingState(context, home)
        val config = state.snapshot()
        val regular = background.fields(grants, home.reports, SystemClock.elapsedRealtime(), selected)
        if (regular != null || config.toString() != prior) {
            val fields = regular ?: JSONObject().put("permissions", grants.fields())
            fields.put("location_v1", config)
            if (!state.authorized) fields.put("location", JSONObject.NULL)
            if (report(fields)) prior = config.toString()
        }
        delay(if (state.remote) 2_000 else 10_000)
    }
}
