package com.smartqasa.view.kiosk

import android.app.WallpaperManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.appcompat.content.res.AppCompatResources
import com.smartqasa.view.R

internal fun applyWallpaper(context: Context, which: Int, photo: Boolean, image: () -> Bitmap): Boolean {
    val manager = WallpaperManager.getInstance(context)
    if (!manager.isWallpaperSupported || !manager.isSetWallpaperAllowed) return false
    val bitmap = image()
    if (!photo) {
        val icon = checkNotNull(AppCompatResources.getDrawable(context, R.drawable.smartqasa)).mutate()
        icon.setTint(Color.WHITE)
        icon.setBounds(220, 575, 740, 705)
        icon.draw(Canvas(bitmap))
    }
    return manager.setBitmap(bitmap, null, false, which) > 0
}
