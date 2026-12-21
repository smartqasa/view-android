package com.smartqasa.view.kiosk

import android.Manifest
import android.app.WallpaperManager
import android.content.Context
import android.content.SharedPreferences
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
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextClock
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.content.res.AppCompatResources
import androidx.core.graphics.createBitmap
import androidx.core.view.children
import androidx.lifecycle.lifecycleScope
import com.smartqasa.view.R
import com.smartqasa.view.core.DisplayMode
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal val SharedPreferences.saverMinutes get() = getInt("minutes", 5)

internal class KioskScreen(
    private val activity: AppCompatActivity,
    private val controller: KioskController,
    private val changed: () -> Unit = {},
    private val dashEngaged: () -> Boolean = { false },
) {
    val prefs = activity.getSharedPreferences("tablet", Context.MODE_PRIVATE)
    private val motion = MotionWake(activity)
    private val parent get() = activity.findViewById<ViewGroup>(android.R.id.content)
    private var display = DisplayMode()
    private var cover: FrameLayout? = null
    private var fallback: FrameLayout? = null
    private var waking = false
    val wantsDash get() = state == "Screensaver" && !waking && !customPhoto
    private var underneath = emptyMap<View, Int>()
    private var download: Job? = null
    private var resumed = false
    private var touching = false
    private val saver = Runnable { if (resumed && activity.hasWindowFocus()) show(false) }
    val covered get() = cover != null
    @Volatile var state: String = "Dashboard"
        private set
    val delay get() = prefs.saverMinutes
    val useMotion get() = prefs.getBoolean("motion", true)
    // Some Android images advertise a front camera even when none is connected.
    // Reading the lens direction does not open the camera or start analysis.
    val hasCamera: Boolean get() {
        if (!activity.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_FRONT)) return false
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
        if (covered && mode.kiosk) {
            dim(state == "Blank")
        } else dismiss()
    }

    fun resume() { resumed = true; reset() }
    fun pause() { resumed = false; touching = false; dismiss() }
    fun close() { pause(); motion.release() }

    fun touch(active: Boolean) {
        touching = active
        reset()
    }

    fun reset() {
        parent.removeCallbacks(saver)
        if (resumed && display.kiosk && !touching && !covered && delay > 0) parent.postDelayed(saver, delay * 60_000L)
    }

    fun wake() {
        if (waking) return
        if (covered && dashEngaged()) {
            waking = true
            motion.stop()
            changed()
        } else dismiss()
    }

    fun settled() {
        if (waking) dismiss()
    }

    fun revealDash(active: Boolean) {
        fallback?.visibility = if (active && wantsDash) View.INVISIBLE else View.VISIBLE
    }

    private fun dismiss() {
        motion.stop()
        waking = false
        fallback = null
        download?.cancel()
        cover?.let { parent.removeView(it) }
        cover = null
        underneath.forEach { (child, previous) -> child.importantForAccessibility = previous }
        underneath = emptyMap()
        state = "Dashboard"
        controller.apply(display)
        reset()
    }

    private fun dim(blank: Boolean) {
        activity.window.attributes = activity.window.attributes.apply {
            screenBrightness = if (blank) 0.01f else minOf(0.18f, display.windowBrightness ?: 1f)
        }
    }

    fun show(blank: Boolean) {
        if (!display.kiosk || !resumed) return
        if (covered && !waking && blank == (state == "Blank")) return
        dismiss()
        parent.removeCallbacks(saver)
        val layer = FrameLayout(activity).apply {
            if (blank) setBackgroundColor(Color.BLACK)
            contentDescription = context.getString(R.string.screen_return)
            keepScreenOn = true
            isFocusableInTouchMode = true
            setOnClickListener { wake() }
        }
        cover = layer
        state = if (blank) "Blank" else "Screensaver"
        underneath = parent.children.associateWith { it.importantForAccessibility }
        underneath.keys.forEach { it.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS }
        parent.addView(layer, -1, -1)
        layer.requestFocus()
        dim(blank)
        if (blank) {
            changed()
            return
        }
        // The native layer stays above the WebView to consume the entire wake gesture,
        // even when only the in-dashboard clock is visible.
        val local = FrameLayout(activity).apply {
            setBackgroundColor(Color.BLACK)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }
        fallback = local
        layer.addView(local, -1, -1)
        val background = ImageView(activity).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        local.addView(background, -1, -1)
        download = activity.lifecycleScope.launch {
            val bitmap = withContext(Dispatchers.IO) { saverBitmap() }
            if (layer === cover) background.setImageBitmap(bitmap)
        }
        local.addView(View(activity).apply { setBackgroundColor(0x65000000) }, -1, -1)
        val stack = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER }
        val density = activity.resources.displayMetrics.density
        stack.addView(TextClock(activity).apply {
            textSize = 60f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            format12Hour = "h:mm a"
            format24Hour = "HH:mm"
        })
        val hint = TextView(activity).apply {
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            textSize = 16f
            val margin = (24 * density).toInt()
            setPadding(margin, (6 * density).toInt(), margin, 0)
            setText(R.string.wake_hint)
        }
        stack.addView(hint)
        local.addView(stack, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER))
        local.addView(ImageView(activity).apply {
            setImageResource(R.drawable.smartqasa)
            setColorFilter(Color.WHITE)
        }, FrameLayout.LayoutParams((146*density).toInt(),(42*density).toInt(),Gravity.CENTER_HORIZONTAL or Gravity.BOTTOM)
            .apply { bottomMargin = (44*density).toInt() })
        changed()
        if (motionReady) {
            hint.setText(R.string.motion_hint)
            motion.start(::wake) { hint.setText(R.string.motion_error) }
        }
    }

    private fun saverBitmap(): Bitmap {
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
                    val manager = WallpaperManager.getInstance(activity)
                    check(manager.isWallpaperSupported && manager.isSetWallpaperAllowed)
                    val background = saverBitmap()
                    val bitmap = if (photo.isFile) background else background.apply {
                        val icon = checkNotNull(AppCompatResources.getDrawable(activity, R.drawable.smartqasa)).mutate()
                        icon.setTint(Color.WHITE)
                        icon.setBounds(220,575,740,705)
                        icon.draw(Canvas(this))
                    }
                    manager.setBitmap(bitmap, null, false, which) > 0
                }.getOrDefault(false)
            }
            activity.note(if (ok) R.string.wallpaper_done else R.string.not_supported)
        }
    }
}
