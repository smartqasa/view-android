package com.smartqasa.view.kiosk

import android.view.Window
import android.view.WindowManager.LayoutParams
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.smartqasa.view.core.DisplayMode

internal fun Window.viewBrightness(level: Float) {
    if (attributes.screenBrightness != level) attributes = attributes.apply { screenBrightness = level }
}

/** Only changes this window. Managed lock task policy belongs to a device administrator. */
class KioskController(private val window: Window) {
    private val bars = WindowCompat.getInsetsController(window, window.decorView)
    private val systemBars = WindowInsetsCompat.Type.systemBars()

    fun apply(mode: DisplayMode) {
        if (mode.preventSleep) window.addFlags(LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(LayoutParams.FLAG_KEEP_SCREEN_ON)

        brightness(mode)
        if (mode.kiosk) {
            bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hideBars()
        } else {
            bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_DEFAULT
            bars.show(systemBars)
        }
    }

    fun brightness(mode: DisplayMode) {
        window.viewBrightness(mode.windowBrightness ?: LayoutParams.BRIGHTNESS_OVERRIDE_NONE)
    }

    fun hideBars() = bars.hide(systemBars)
}
