package com.smartqasa.view.apps

import com.smartqasa.view.kiosk.SETTINGS_TIMEOUT_MS

/** One trip from unlocked settings to Android's local file chooser. No process restoration. */
internal class PickerSession(private val started: Long) {
    private var valid = true
    fun revoke() { valid = false }
    fun take(now: Long, sameHome: Boolean, unlocked: Boolean, localDocument: Boolean): Boolean {
        val open = valid && sameHome && unlocked && localDocument && now - started in 0 until SETTINGS_TIMEOUT_MS
        revoke()
        return open
    }
}
