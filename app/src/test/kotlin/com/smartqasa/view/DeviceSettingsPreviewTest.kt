package com.smartqasa.view

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.graphics.Bitmap
import android.graphics.Canvas
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.LinkAddress
import android.net.LinkProperties
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.children
import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.core.DisplayMode
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.util.ReflectionHelpers
import com.smartqasa.view.kiosk.Controls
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

    @Test @Config(qualifiers = "w411dp-h915dp-night-xhdpi")
    fun connectedDrawer() = draw("connected", kiosk = Product.kiosk, connected = true)

    @Test @Config(qualifiers = "w411dp-h915dp-notnight-xhdpi")
    fun connectedLight() = draw("connected-light", kiosk = Product.kiosk, connected = true)

    @Test @Config(qualifiers = "w1024dp-h768dp-land-night-mdpi")
    fun landscape() = draw("landscape", kiosk = Product.kiosk, connected = true)

    @Test @Config(qualifiers = "w1024dp-h768dp-land-notnight-mdpi")
    fun lightLandscape() = draw("light-landscape", kiosk = Product.kiosk, connected = true)

    @Test @Config(qualifiers = "w800dp-h1200dp-port-night-mdpi")
    fun portrait() = draw("portrait", kiosk = Product.kiosk, connected = true)

    @Test @Config(qualifiers = "w800dp-h1200dp-port-notnight-mdpi")
    fun portraitLight() = draw("light-portrait", kiosk = Product.kiosk, connected = true)

    @Test @Config(qualifiers = "w390dp-h844dp-notnight-mdpi")
    fun phoneSize() = draw("phone", kiosk = Product.kiosk, connected = true)

    private fun draw(name: String, kiosk: Boolean = true, connected: Boolean = false) {
        val app = RuntimeEnvironment.getApplication()
        val manager = app.getSystemService(ConnectivityManager::class.java)
        if (connected) {
            val address = LinkAddress::class.java.getConstructor(String::class.java).newInstance("192.0.2.25/24")
            shadowOf(manager).setLinkProperties(checkNotNull(manager.activeNetwork), LinkProperties().apply {
                setLinkAddresses(listOf(address))
            })
        } else shadowOf(manager).setActiveNetworkInfo(null)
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
        if (connected && !kiosk) {
            // Personal View keeps its existing settings-page access rules.
            val eligible: ((Boolean) -> Unit) -> Unit = { it(true) }
            val controls = ReflectionHelpers.getField<Controls>(activity, "device")
            ReflectionHelpers.setField(controls, "androidSettingsAllowed", eligible)
        }
        if (kiosk) activity.unlockSettings()
        else activity.openPhoneDrawer()
        val dialog = settingsPage()
        val root = checkNotNull(dialog.findViewById<ViewGroup>(R.id.device_settings_page))
        drawPage(activity, root, name)
        if (connected) {
            val ip = checkNotNull(root.findViewById<TextView>(R.id.device_ip))
            assertTrue(ip.text.endsWith("192.0.2.25"))
            assertTrue(root.findViewById<View>(R.id.exitView) != null)
            val shortcut = root.findViewById<View>(R.id.androidSettings)
            assertEquals(kiosk, shortcut != null)
            if (kiosk) {
                assertEquals("Android settings", checkNotNull(shortcut).contentDescription.toString())
                val actions = (shortcut.parent as ViewGroup).children
                    .filter { it.isClickable && it.visibility == View.VISIBLE }.map { it.id }.toList()
                assertEquals(listOf(R.id.playStore, R.id.androidSettings, R.id.exitView), actions.takeLast(3))
            }
            chooseSetting(R.id.openSettings)
            assertEquals(!kiosk, root.findViewById<View>(R.id.androidSettings)?.visibility == View.VISIBLE)
            assertEquals(Product.managed, root.findViewById<View>(R.id.tabletApps) != null)
            drawPage(activity, root, "index-$name")
            dialog.dismiss()
            controller.pause().stop().destroy()
            return
        }
        chooseSetting(R.id.openSettings)
        drawPage(activity, root, "index-$name")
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
        val (w, h) = when (name.substringAfterLast('-')) {
            "landscape" -> 1024 to 768
            "portrait" -> 800 to 1200
            "phone" -> 390 to 844
            else -> 822 to 1830
        }
        root.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        val width = root.measuredWidth
        if (root.findViewById<View>(R.id.openSettings) != null) assertTrue(width in 1 until w)
        else assertEquals(w, width)
        root.layout(0, 0, width, h)
        if (name == "connected") {
            val list = root.findViewById<View>(R.id.device_ip).parent as ViewGroup
            (list.parent as ScrollView).scrollTo(0, list.height)
        }
        val image = Bitmap.createBitmap(width, h, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(image))
        assertEquals(activity.getColor(R.color.canvas), image.getPixel(0, 0))
        assertTrue((10 until h step 4).any { image.getPixel(130, it) == activity.getColor(R.color.panel) })
        val path = File("build/reports/previews/${BuildConfig.FLAVOR}-settings-$name.png")
        path.parentFile.mkdirs()
        path.outputStream().use { check(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
    }
}
