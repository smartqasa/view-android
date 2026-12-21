package com.smartqasa.view.kiosk

import android.content.Context

@Suppress("UNUSED_PARAMETER")
internal object AppReturn {
    fun begin(context: Context, lock: KioskLock, app: String, minutes: Int): Unit = error("Not a managed tablet")
    fun end(context: Context) = Unit
}
