package com.smartqasa.view

import android.graphics.Bitmap
import android.graphics.Canvas
import android.media.AudioManager
import android.net.ConnectivityManager
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.Button
import android.widget.ScrollView
import androidx.appcompat.app.AlertDialog
import androidx.core.view.descendants
import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.core.DisplayMode
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import java.io.File
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class VolumePreviewTest {
    @Test @Config(qualifiers = "w320dp-h568dp-night-xhdpi")
    fun compactDark() = preview("compact-dark", 640, 1136)

    @Test @Config(qualifiers = "w390dp-h844dp-notnight-xhdpi")
    fun phoneLight() = preview("phone-light", 780, 1688)

    @Test @Config(qualifiers = "w1280dp-h800dp-land-night-mdpi")
    fun tabletDark() = preview("tablet-dark", 1280, 800)

    private fun preview(size: String, width: Int, height: Int) {
        val app = RuntimeEnvironment.getApplication()
        shadowOf(app.getSystemService(ConnectivityManager::class.java)).setActiveNetworkInfo(null)
        val audio = app.getSystemService(AudioManager::class.java)
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, 6, 0)
        audio.setStreamVolume(AudioManager.STREAM_ALARM, 5, 0)
        audio.setStreamVolume(AudioManager.STREAM_NOTIFICATION, 2, 0)
        val site = checkNotNull(Dashboard.forSetup("https://home.example.org"))
        SettingsStore(app).save(Configuration(site, DisplayMode(kiosk = Product.kiosk, brightness = 70),
            credential = "fixture", installId = "fixture"))
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val activity = controller.get()
            if (Product.kiosk) activity.unlockSettings() else activity.openPhoneDrawer()
            chooseSetting(R.id.deviceControls)
            settleDrawer()
            val drawer = settingsPage()
            val page = checkNotNull(drawer.findViewById<ViewGroup>(R.id.device_settings_page))
            page.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
            page.layout(0, 0, width, height)
            val row = checkNotNull(page.findViewById<View>(R.id.volumeAdjustments))
            assertTrue(row.isShown && row.width > 0 && row.height > 0)
            val frame = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(frame)
            page.draw(canvas)
            save(frame, "$size-settings")

            chooseSetting(R.id.volumeAdjustments)
            settleDrawer()
            val dialog = ShadowDialog.getLatestDialog() as AlertDialog
            val window = checkNotNull(dialog.window)
            val decor = window.decorView as ViewGroup
            val requested = window.attributes.width
            val widthSpec = if (requested > 0) {
                MeasureSpec.makeMeasureSpec(requested, MeasureSpec.EXACTLY)
            } else MeasureSpec.makeMeasureSpec(width, MeasureSpec.AT_MOST)
            decor.measure(widthSpec, MeasureSpec.makeMeasureSpec(height, MeasureSpec.AT_MOST))
            decor.layout(0, 0, decor.measuredWidth, decor.measuredHeight)
            assertTrue(decor.width in 1..width && decor.height in 1..height)
            val panel = checkNotNull(dialog.findViewById<ScrollView>(R.id.volumePanel))
            assertTrue(panel.isShown && panel.width > 0 && panel.height > 0)
            assertTrue(decor.descendants.filterIsInstance<Button>().any { it.isShown && it.height > 0 })
            // The native window manager normally composites these two windows.
            fun render(name: String) {
                page.draw(canvas)
                canvas.drawARGB((window.attributes.dimAmount * 255).roundToInt(), 0, 0, 0)
                canvas.save()
                canvas.translate((width - decor.width) / 2f, (height - decor.height) / 2f)
                decor.draw(canvas)
                canvas.restore()
                save(frame, name)
            }
            render("$size-dialog")
            val content = panel.getChildAt(0)
            if (content.height > panel.height) {
                panel.scrollTo(0, content.height)
                assertTrue(content.bottom - panel.scrollY <= panel.height)
                render("$size-scrolled")
            }
            dialog.dismiss()
            drawer.dismiss()
        } finally {
            controller.pause().stop().destroy()
        }
    }

    private fun save(frame: Bitmap, name: String) {
        val file = File("build/reports/previews/${BuildConfig.FLAVOR}-volume-$name.png")
        checkNotNull(file.parentFile).mkdirs()
        file.outputStream().use { check(frame.compress(Bitmap.CompressFormat.PNG, 100, it)) }
    }
}
