package com.smartqasa.view

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.graphics.Bitmap
import android.graphics.Canvas
import android.media.AudioManager
import android.net.ConnectivityManager
import android.view.View
import android.view.ViewGroup
import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.core.DisplayMode
import com.smartqasa.view.mobile.ViewAdmin
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DeviceSettingsPreviewTest {
    @Test @Config(qualifiers = "w411dp-h915dp-notnight-xhdpi")
    fun light() = draw("light")

    @Test @Config(qualifiers = "w411dp-h915dp-night-xhdpi")
    fun dark() = draw("dark")

    private fun draw(name: String) {
        val app = RuntimeEnvironment.getApplication()
        shadowOf(app.getSystemService(ConnectivityManager::class.java)).setActiveNetworkInfo(null)
        val audio = app.getSystemService(AudioManager::class.java)
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, 6, 0)
        audio.setStreamVolume(AudioManager.STREAM_ALARM, 5, 0)
        val site = checkNotNull(Dashboard.forSetup("https://home.example.org"))
        val admin = ComponentName(app, ViewAdmin::class.java)
        shadowOf(app.getSystemService(DevicePolicyManager::class.java)).apply {
            setActiveAdmin(admin)
            setDeviceOwner(admin)
        }
        SettingsStore(app).save(Configuration(site, DisplayMode(kiosk = true, brightness = 70),
            credential = "fixture", webhook = "fixture", beta = true))
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        activity.onBackPressedDispatcher.onBackPressed()
        val dialog = settingsPage()
        val root = checkNotNull(dialog.findViewById<ViewGroup>(R.id.device_settings_page))
        drawPage(activity, root, name)
        chooseSetting(R.id.viewUpdates)
        drawPage(activity, root, "updates-$name")
        chooseSetting(R.id.settings_back, R.id.kioskMode)
        drawPage(activity, root, "kiosk-$name")
        dialog.dismiss()
        controller.pause().stop().destroy()
    }

    private fun drawPage(activity: MainActivity, root: ViewGroup, name: String) {
        val w = 822
        val h = 1830
        root.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, w, h)
        val image = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(image))
        assertEquals(activity.getColor(R.color.canvas), image.getPixel(0, 0))
        assertTrue((10 until h step 4).any { image.getPixel(130, it) == activity.getColor(R.color.panel) })
        val path = File("build/reports/previews/settings-$name.png")
        path.parentFile.mkdirs()
        path.outputStream().use { check(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
    }
}
