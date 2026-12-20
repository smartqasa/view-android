package com.smartqasa.view.core

/** Zero brightness follows Android. The remaining values are window-only percentages. */
data class DisplayMode(
    val kiosk: Boolean = false,
    val keepAwake: Boolean = true,
    val brightness: Int = 0,
) {
    val preventSleep: Boolean get() = kiosk && keepAwake
    val windowBrightness: Float?
        get() = if (kiosk && brightness in 10..100) brightness / 100f else null
}
