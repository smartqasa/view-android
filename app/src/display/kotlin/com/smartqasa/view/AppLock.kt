package com.smartqasa.view

import android.content.Intent
import androidx.appcompat.app.AppCompatActivity
import com.smartqasa.view.kiosk.DeviceSettings

// Shared displays keep their existing Kiosk PIN and recovery flow.
@Suppress("UNUSED_PARAMETER")
internal class AppLock(host: MainActivity) {
    val enabled get() = false
    val waitingForChange get() = false
    fun onCreate(firstLaunch: Boolean) = false
    fun onReturn() = false
    fun onResume() = Unit
    fun onStop() = Unit
    fun onDestroy() = Unit
    fun remember(intent: Intent) = Unit
    fun takeShortcut(): Intent? = null
}

@Suppress("UNUSED_PARAMETER")
internal fun DeviceSettings.personalSecurityRows(activity: AppCompatActivity, saved: Configuration) = Unit
