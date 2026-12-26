package com.smartqasa.view

import android.content.Context
import android.net.ConnectivityManager
import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.widget.CompoundButton
import android.widget.TextView
import androidx.core.view.children
import androidx.core.view.descendants
import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.core.DisplayMode
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37])
class PhoneSensorSettingsTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val store get() = SettingsStore(app)
    private val home = checkNotNull(Dashboard.forSetup("https://home.example.org/portal"))
    private val selection = setOf("phone_wifi_enabled", "phone_screen_timeout", "phone_volume_alarm", "phone_power_save")

    @Test fun upgradingAndChangingRegistrationCannotOptIn() {
        app.getSharedPreferences("view", Context.MODE_PRIVATE).edit()
            .putString("address", home.url).putBoolean("kiosk", false).putBoolean("reports", true)
            .putString("credential", "sealed").putString("installId", "first").commit()
        val old = checkNotNull(store.read())
        assertTrue(old.phoneSensors.isEmpty())
        val chosen = old.copy(phoneSensors = selection + "unknown_key")
        val accepted = if (Product.kiosk) emptySet() else selection
        assertEquals(accepted, chosen.phoneSensors)
        store.save(chosen.copy(reports = false))
        val paused = checkNotNull(store.read())
        assertFalse(paused.reports)
        assertEquals(accepted, paused.phoneSensors)
        val room = checkNotNull(home.withPath("/room"))
        assertEquals(accepted, paused.copy(reports = true, dashboard = room).phoneSensors)
        assertTrue(chosen.copy(installId = null).phoneSensors.isEmpty())
        assertTrue(chosen.copy(installId = "second").phoneSensors.isEmpty())
        assertTrue(chosen.copy(credential = null).phoneSensors.isEmpty())
        assertTrue(chosen.copy(display = DisplayMode(kiosk = true)).phoneSensors.isEmpty())
        val other = checkNotNull(Dashboard.forSetup("https://other.example.org/portal"))
        assertTrue(chosen.copy(dashboard = other).phoneSensors.isEmpty())
        store.revoke("first")
        assertTrue(checkNotNull(store.read()).phoneSensors.isEmpty())
    }

    @Test @Config(sdk = [31, 37], qualifiers = "w390dp-h844dp-xhdpi")
    fun eachSwitchIsIndependentAndOnlyPersonalViewShowsThePage() {
        if (Build.VERSION.SDK_INT < 33)
            shadowOf(app).grantPermissions(app.packageName + ".DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
        shadowOf(app.getSystemService(ConnectivityManager::class.java)).setActiveNetworkInfo(null)
        store.save(Configuration(home, DisplayMode(kiosk = Product.kiosk), "sealed", installId = "first", reports = true))
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val host = controller.get()
        if (Product.kiosk) host.unlockSettings() else host.openPhoneDrawer()
        chooseSetting(R.id.openSettings, R.id.sharingSettings)
        val page = settingsPage()
        if (Product.kiosk) {
            assertNull(page.findViewById<View>(R.id.phoneSensors))
        } else {
            val root = checkNotNull(page.findViewById<ViewGroup>(R.id.device_settings_page))
            fun title() = root.findViewById<TextView>(R.id.settings_title).text.toString()
            fun rows() = root.descendants.filterIsInstance<ViewGroup>()
                .filter { row -> row.children.any { it is CompoundButton } }.toList()
            fun checked(row: ViewGroup) = row.children.filterIsInstance<CompoundButton>().single().isChecked
            chooseSetting(R.id.phoneSensors)
            assertEquals("Phone sensors", title())
            fun openCategory(name: String) {
                assertTrue(root.descendants.first { it.isClickable &&
                    it.contentDescription?.startsWith("$name, ") == true }.performClick())
                assertEquals(name, title())
            }
            assertTrue(rows().isEmpty())
            assertTrue(PhoneSensorChoices.groups.keys.all { group ->
                root.descendants.filterIsInstance<TextView>().any { it.text == host.getString(group) }
            })
            val chosen = mutableSetOf<String>()
            for ((id, group) in PhoneSensorChoices.groups) {
                openCategory(host.getString(id))
                assertEquals(group.size, rows().size)
                assertTrue(rows().all { it.isEnabled && !checked(it) })
                for ((index, key) in group.keys.withIndex()) {
                    rows()[index].performClick()
                    assertTrue(checked(rows()[index]), key)
                    chosen.add(key)
                    assertEquals(chosen.toSet(), store.read()?.phoneSensors)
                }
                page.onBackPressedDispatcher.onBackPressed()
            }
            openCategory(host.getString(R.string.phone_wifi))
            val first = rows().first()
            rows().first().performClick()
            first.performClick() // Detached, cannot restore an old choice.
            assertFalse(checked(rows().first()))
            assertEquals(PhoneSensorChoices.keys.drop(1).toSet(), store.read()?.phoneSensors)
            assertNull(shadowOf(host).lastRequestedPermission)
            assertFalse(checkNotNull(store.read()).shareLocation)
            page.onBackPressedDispatcher.onBackPressed()
            page.onBackPressedDispatcher.onBackPressed()
            assertEquals("Status and location", title())
            assertTrue(root.findViewById<View>(R.id.phoneSensors).contentDescription.contains("20 of 145"))
            chooseSetting(R.id.reports, R.id.phoneSensors)
            assertFalse(checkNotNull(store.read()).reports)
            assertTrue(root.descendants.filterIsInstance<TextView>()
                .any { it.text == host.getString(R.string.phone_sensors_paused) })
            openCategory(host.getString(R.string.phone_power))
            rows().last().performClick()
            assertFalse(checkNotNull(store.read()).reports)
            assertEquals(19, checkNotNull(store.read()).phoneSensors.size)
            chooseSetting(R.id.settings_back, R.id.settings_back, R.id.settings_back)
            assertEquals("Settings", title())
        }
        page.dismiss()
        controller.pause().stop().destroy()
    }
}
