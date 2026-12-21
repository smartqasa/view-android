package com.smartqasa.view.mobile

import android.content.Context
import android.os.Build
import android.os.SystemClock
import com.smartqasa.view.Configuration
import kotlinx.coroutines.delay
import org.json.JSONObject

internal const val PERMISSION_INTERVAL = 240_000L

/** Minimal independent grants for a live 0.3.2 subscription. No device telemetry. */
internal data class DevicePermissions(val finder: Boolean = false, val reboot: Boolean = false) {
    fun fields() = JSONObject().put("finder", finder).put("reboot", reboot)

    companion object {
        fun canReboot(context: Context, home: Configuration) = home.deliveryEnabled && home.display.kiosk &&
            home.reports && home.remoteReboot && Build.VERSION.SDK_INT >= 31 && ManagedDevice(context).canReboot()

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
    private var last: DevicePermissions? = null
    private var next = 0L
    private var sharing = false

    fun fields(current: DevicePermissions, reports: Boolean, now: Long): JSONObject? {
        val grants = current.copy(reboot = false)
        val withdraw = sharing && !reports
        sharing = reports
        if (!withdraw && grants == last && now < next) return null
        val fields = JSONObject().put("permissions", grants.fields())
        if (last == null || withdraw) {
            fields.put("status", JSONObject.NULL)
            if (retention && reports) fields.put("retain_battery", true)
        }
        last = grants
        next = now + PERMISSION_INTERVAL
        return fields
    }
}

internal suspend fun PushChannel.backgroundPermissions(context: Context, current: () -> Configuration) {
    val background = BackgroundPermissions(supportsBatteryRetention)
    while (true) {
        val home = current()
        val grants = DevicePermissions.read(context, home, foreground = false, service = true)
        background.fields(grants, home.reports, SystemClock.elapsedRealtime())?.let { report(it) }
        delay(10_000)
    }
}
