package com.smartqasa.view

import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.ConnectivityManager
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.CompoundButton
import android.widget.ScrollView
import android.widget.TextView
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
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PhoneSensorPreviewTest {
    @Test @Config(qualifiers = "w320dp-h568dp-notnight-xhdpi")
    fun compact() = preview("compact", 640, 1136)

    @Test @Config(qualifiers = "w411dp-h915dp-night-xhdpi")
    fun dark() = preview("dark", 822, 1830)

    private fun preview(size: String, width: Int, height: Int) {
        val app = RuntimeEnvironment.getApplication()
        shadowOf(app.getSystemService(ConnectivityManager::class.java)).setActiveNetworkInfo(null)
        val site = checkNotNull(Dashboard.forSetup("https://example.org"))
        val selected = setOf("phone_wifi_connected", "phone_wifi_signal", "phone_screen_brightness",
            "phone_volume_media", "phone_music_active", "phone_battery_state", "phone_charger_type")
        SettingsStore(app).save(Configuration(site, DisplayMode(), "sealed", installId = "preview",
            reports = true, phoneSensors = selected))
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            controller.get().openPhoneDrawer()
            chooseSetting(R.id.openSettings, R.id.sharingSettings, R.id.phoneSensors)
            settleDrawer()
            val page = checkNotNull(settingsPage().findViewById<ViewGroup>(R.id.device_settings_page))
            page.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
            page.layout(0, 0, width, height)
            val scroll = page.descendants.filterIsInstance<ScrollView>().single()
            val switches = scroll.descendants.filterIsInstance<CompoundButton>().toList()
            assertTrue(switches.isEmpty())
            val counts = scroll.descendants.mapNotNull { it.contentDescription?.toString() }
                .mapNotNull { Regex("(\\d+) of (\\d+)$").find(it)?.groupValues }.toList()
            assertEquals(145, counts.sumOf { it[2].toInt() })
            assertEquals(selected.size, counts.sumOf { it[1].toInt() })
            for (label in scroll.descendants.filterIsInstance<TextView>().filter { it.text.isNotEmpty() }) {
                assertTrue(label.width > 0 && label.lineCount > 0, label.text.toString())
                assertTrue(label.height >= label.layout.height, label.text.toString())
                assertEquals(0, label.layout.getEllipsisCount(label.lineCount - 1))
            }
            fun render(part: String) {
                val image = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                page.draw(Canvas(image))
                val file = File("build/reports/previews/personal-sensors-$size-$part.png")
                checkNotNull(file.parentFile).mkdirs()
                file.outputStream().use { check(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            }
            render("top")
            val list = scroll.getChildAt(0)
            scroll.scrollTo(0, list.height)
            assertTrue(list.bottom - scroll.scrollY <= scroll.height)
            render("bottom")
            scroll.descendants.single { it.contentDescription?.toString() == "Health Connect, 0 of 37" }.performClick()
            settleDrawer()
            page.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
            page.layout(0, 0, width, height)
            scroll.scrollTo(0, 0)
            assertEquals(37, scroll.descendants.filterIsInstance<CompoundButton>().count())
            render("health")
            settingsPage().dismiss()
        } finally {
            controller.pause().stop().destroy()
        }
    }
}
