package com.smartqasa.view.kiosk

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.net.Uri
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.appcompat.app.AppCompatActivity
import androidx.core.graphics.createBitmap
import androidx.core.view.children
import androidx.lifecycle.lifecycleScope
import com.smartqasa.view.R
import com.smartqasa.view.core.DisplayMode
import com.smartqasa.view.core.Motion
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class KioskScreen(
    private val activity: AppCompatActivity,
    private val controller: KioskController,
    private val changed: () -> Unit = {},
    private val brightnessChanged: () -> Unit = {},
) {
    val prefs = activity.getSharedPreferences("tablet", Context.MODE_PRIVATE)
    private val motion = MotionWake(activity)
    private val parent get() = activity.findViewById<ViewGroup>(android.R.id.content)
    private var display = DisplayMode()
    private var portal: PortalBrightness? = null
    private var manualFor: PortalBrightness? = null
    private var saverLevel: Int? = null
    // HA and the local slider describe the dashboard even under a saver or blank cover.
    val dashboardBrightness: Int
        get() = portal?.takeUnless { it.sameTarget(manualFor) }?.level ?: display.brightness
    private val effectiveDisplay get() = display.copy(brightness = saverLevel ?: dashboardBrightness)

    fun portalBrightness(next: PortalBrightness?, active: Boolean) {
        val saver = if (active) next?.saver else null
        if (portal == next && saverLevel == saver) return
        val previous = dashboardBrightness
        if (next?.level != null && !next.sameTarget(manualFor)) manualFor = null
        portal = next
        saverLevel = saver
        if (!covered) controller.brightness(effectiveDisplay)
        if (previous != dashboardBrightness) brightnessChanged()
    }

    /** An explicit manual choice wins even if it repeats the stored pre-Portal value. */
    fun manualBrightness() {
        val previous = dashboardBrightness
        manualFor = portal
        if (!covered) controller.brightness(effectiveDisplay)
        if (previous != dashboardBrightness) brightnessChanged()
    }

    fun forgetBrightness() {
        manualFor = null
        portalBrightness(null, false)
    }

    private var cover: FrameLayout? = null
    private var underneath = emptyMap<View, Int>()
    private var resumed = false
    val covered get() = cover != null
    @Volatile var state: String = "Dashboard"
        private set
    val useMotion get() = prefs.getBoolean("motion", true)
    // Some Android images advertise a front camera even when none is connected.
    // Reading the lens direction does not open the camera or start analysis.
    val hasCamera: Boolean get() {
        if (!com.smartqasa.view.Product.kiosk || !activity.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_FRONT)) return false
        return runCatching {
            val manager = activity.getSystemService(CameraManager::class.java)
            manager.cameraIdList.any { id ->
                manager.getCameraCharacteristics(id)[CameraCharacteristics.LENS_FACING] ==
                    CameraCharacteristics.LENS_FACING_FRONT
            }
        }.getOrDefault(false)
    }
    val motionApproved get() = prefs.getBoolean("motion", false) &&
        activity.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
    val motionReady get() = motionApproved && hasCamera
    private val photo get() = File(activity.filesDir, "saver.jpg")
    val customPhoto get() = photo.isFile

    fun configure(mode: DisplayMode) {
        display = mode
        when {
            !mode.kiosk -> { forgetBrightness(); dismiss() }
            covered -> dim()
            else -> controller.apply(effectiveDisplay)
        }
    }

    fun resume() { resumed = true }
    fun pause() { resumed = false; portalBrightness(null, false); dismiss() }
    fun close() { pause(); motion.release() }

    fun monitor(sensitivity: Motion.Sensitivity?, signal: () -> Unit) {
        if (sensitivity == null || !resumed || !display.kiosk || covered || !motionReady)
            motion.stop()
        else motion.start(sensitivity, signal) { /* Tap remains available if the camera fails. */ }
    }

    fun wake() {
        if (!covered) return
        dismiss()
        changed()
    }

    private fun dismiss() {
        motion.stop()
        cover?.let { parent.removeView(it) }
        cover = null
        underneath.forEach { (child, previous) -> child.importantForAccessibility = previous }
        underneath = emptyMap()
        state = "Dashboard"
        controller.apply(effectiveDisplay)
    }

    private fun dim() {
        activity.window.attributes = activity.window.attributes.apply { screenBrightness = 0.01f }
    }

    /** Only an explicit local or authorized remote request can blank the display. */
    fun blank() {
        if (!display.kiosk || !resumed || covered) return
        motion.stop()
        val layer = FrameLayout(activity).apply {
            setBackgroundColor(Color.BLACK)
            contentDescription = context.getString(R.string.screen_return)
            keepScreenOn = true
            isFocusableInTouchMode = true
            setOnClickListener { wake() }
        }
        cover = layer
        state = "Blank"
        underneath = parent.children.associateWith { it.importantForAccessibility }
        underneath.keys.forEach { it.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS }
        parent.addView(layer, -1, -1)
        layer.requestFocus()
        dim()
        changed()
    }

    private fun wallpaperBitmap(): Bitmap {
        if (photo.isFile) BitmapFactory.decodeFile(photo.path)?.let { return it }
        val bitmap = createBitmap(960, 1280)
        val paint = Paint().apply {
            shader = LinearGradient(0f,0f,960f,1280f,
                intArrayOf(0xff171b1e.toInt(),0xff343635.toInt(),0xff856436.toInt()),null, Shader.TileMode.CLAMP)
        }
        Canvas(bitmap).drawPaint(paint)
        return bitmap
    }

    fun picture(uri: Uri?, changed: () -> Unit = {}) {
        activity.lifecycleScope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    if (uri == null) return@runCatching !photo.exists() || photo.delete()
                    require(uri.scheme == "content")
                    val resolver = activity.contentResolver
                    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
                    require(options.outWidth in 1..32000 && options.outHeight in 1..32000)
                    options.inJustDecodeBounds = false
                    while (maxOf(options.outWidth, options.outHeight) / options.inSampleSize.coerceAtLeast(1) > 1920)
                        options.inSampleSize = options.inSampleSize.coerceAtLeast(1) * 2
                    val image = checkNotNull(resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it,null,options) })
                    val temp = File(activity.filesDir, "picture.tmp")
                    temp.outputStream().use { check(image.compress(Bitmap.CompressFormat.JPEG, 92, it)) }
                    temp.renameTo(photo)
                }.getOrDefault(false)
            }
            activity.note(if (ok) R.string.picture_done else R.string.not_supported)
            changed()
        }
    }

    fun wallpaper(which: Int) {
        activity.lifecycleScope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    applyWallpaper(activity, which, photo.isFile, ::wallpaperBitmap)
                }.getOrDefault(false)
            }
            activity.note(if (ok) R.string.wallpaper_done else R.string.not_supported)
        }
    }
}
