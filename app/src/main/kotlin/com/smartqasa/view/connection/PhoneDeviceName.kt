package com.smartqasa.view.connection

import android.content.Context
import android.os.Build
import android.provider.Settings
import com.smartqasa.view.Product

/** Read the Android name only when a personal registration form needs its first suggestion. */
internal fun SetupState.suggestPhoneName(context: Context) {
    if (Product.kiosk || mode?.kiosk != false || nameInitialized || reauth) return
    name = phoneDeviceName(Build.MODEL.orEmpty()) {
        Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME)
    }
}

internal fun phoneDeviceName(model: String, read: () -> String?): String {
    val device = try {
        read()
    } catch (_: RuntimeException) {
        null // Some devices deny access to this setting.
    }
    // Match Page.input's single-line filter, including its handling of surrogate pairs.
    fun field(value: String) = value.replace(Regex("[\\p{Cc}\\p{Zl}\\p{Zp}]+"), " ")
        .trim().take(60).dropLastWhile { it.isHighSurrogate() }.trimEnd()
    return field(device.orEmpty()).ifBlank { field(model) }
}
