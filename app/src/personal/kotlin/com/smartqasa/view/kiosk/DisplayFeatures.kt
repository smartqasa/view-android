@file:Suppress("UNUSED_PARAMETER")

package com.smartqasa.view.kiosk

import android.content.Context
import android.graphics.Bitmap
import com.smartqasa.view.core.Motion

// The personal product has no camera implementation, wallpaper capability or permission for either.
internal class MotionWake(context: Context) {
    fun start(sensitivity: Motion.Sensitivity, wake: () -> Unit, failed: () -> Unit) = failed()
    fun stop() = Unit
    fun release() = Unit
}

internal fun applyWallpaper(context: Context, which: Int, photo: Boolean, image: () -> Bitmap) = false
