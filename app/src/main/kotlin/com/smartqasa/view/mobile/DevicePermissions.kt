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

/** Only the foreground client may advertise administrative controls. */
internal suspend fun PushChannel.backgroundPermissions(current: () -> DevicePermissions) {
    var last: DevicePermissions? = null
    var next = 0L
    while (true) {
        val grants = current().copy(reboot = false)
        val now = SystemClock.elapsedRealtime()
        if (grants != last || now >= next) {
            val fields = JSONObject().put("permissions", grants.fields())
            if (last == null) fields.put("status", JSONObject.NULL)
            report(fields)
            last = grants
            next = now + PERMISSION_INTERVAL
        }
        delay(10_000)
    }
}
