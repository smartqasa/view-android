package com.smartqasa.view

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.graphics.Bitmap
import android.graphics.Canvas
import android.media.AudioManager
import android.net.ConnectivityManager
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.core.DisplayMode
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.concurrent.TimeUnit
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

    @Test @Config(qualifiers = "w411dp-h915dp-notnight-xhdpi")
    fun phoneLight() = draw("phone-light", kiosk = false)

    @Test @Config(qualifiers = "w411dp-h915dp-night-xhdpi")
    fun phoneDark() = draw("phone-dark", kiosk = false)

    private fun draw(name: String, kiosk: Boolean = true) {
        val app = RuntimeEnvironment.getApplication()
        shadowOf(app.getSystemService(ConnectivityManager::class.java)).setActiveNetworkInfo(null)
        val audio = app.getSystemService(AudioManager::class.java)
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, 6, 0)
        audio.setStreamVolume(AudioManager.STREAM_ALARM, 5, 0)
        val site = checkNotNull(Dashboard.forSetup("https://home.example.org"))
        val admin = ComponentName(app, "com.smartqasa.view.mobile.ViewAdmin")
        if (kiosk) shadowOf(app.getSystemService(DevicePolicyManager::class.java)).apply {
            setActiveAdmin(admin)
            setDeviceOwner(admin)
        }
        SettingsStore(app).save(Configuration(site, DisplayMode(kiosk = kiosk, brightness = 70),
            credential = "fixture", installId = "fixture", beta = true))
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        if (kiosk) activity.unlockSettings()
        else activity.openPhoneDrawer()
        val dialog = settingsPage()
        val root = checkNotNull(dialog.findViewById<ViewGroup>(R.id.device_settings_page))
        drawPage(activity, root, name)
        if (kiosk) {
            if (Product.managed) {
                chooseSetting(R.id.viewUpdates)
                drawPage(activity, root, "updates-$name")
                chooseSetting(R.id.settings_back)
            }
            chooseSetting(R.id.kioskMode)
            drawPage(activity, root, "kiosk-$name")
        } else {
            chooseSetting(R.id.dashboardSettings)
            drawPage(activity, root, "dashboard-$name")
        }
        dialog.dismiss()
        controller.pause().stop().destroy()
    }

    private fun drawPage(activity: MainActivity, root: ViewGroup, name: String) {
        // Let Material fields finish moving the label above a pre-filled value.
        shadowOf(Looper.getMainLooper()).idleFor(350, TimeUnit.MILLISECONDS)
        val w = 822
        val h = 1830
        root.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        val width = root.measuredWidth
        if (root.findViewById<View>(R.id.returnHome) != null) assertTrue(width in 1 until w)
        else assertEquals(w, width)
        root.layout(0, 0, width, h)
        val image = Bitmap.createBitmap(width, h, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(image))
        assertEquals(activity.getColor(R.color.canvas), image.getPixel(0, 0))
        assertTrue((10 until h step 4).any { image.getPixel(130, it) == activity.getColor(R.color.panel) })
        val path = File("build/reports/previews/${BuildConfig.FLAVOR}-settings-$name.png")
        path.parentFile.mkdirs()
        path.outputStream().use { check(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
    }
}
