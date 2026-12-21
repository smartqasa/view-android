package com.smartqasa.view

import android.content.Intent
import android.net.ConnectivityManager
import android.os.BatteryManager
import android.os.Looper
import android.widget.Button
import android.widget.TextView
import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.core.DisplayMode
import com.smartqasa.view.kiosk.TabletBattery
import com.smartqasa.view.kiosk.TabletPower
import com.smartqasa.view.mobile.Status
import java.util.concurrent.TimeUnit
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import kotlin.test.*

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37])
class TabletPowerTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val site = checkNotNull(Dashboard.forSetup("https://example.org/dashboard"))
    private val saved = Configuration(site, DisplayMode(Product.kiosk), "sealed", reports = false)
    private val low = TabletBattery(12, plugged = false, low = true)
    private fun sticky(level: Int = 12, plugged: Int = 0) = Intent(Intent.ACTION_BATTERY_CHANGED)
        .putExtra(BatteryManager.EXTRA_LEVEL, level).putExtra(BatteryManager.EXTRA_SCALE, 100)
        .putExtra(BatteryManager.EXTRA_PLUGGED, plugged)

    @Test fun useAndroidLowAndActualExternalPowerEvenWhenNotCharging() {
        val intent = sticky(22, BatteryManager.BATTERY_PLUGGED_USB)
            .putExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_NOT_CHARGING)
            .putExtra(BatteryManager.EXTRA_BATTERY_LOW, true)
        assertEquals(TabletBattery(22, true, true), TabletBattery.read(intent))
        assertEquals(false, TabletBattery.read(intent, false)?.low)
        assertEquals(true, TabletBattery.read(sticky(37), true)?.low)
        assertEquals(false, TabletBattery.read(sticky(11).putExtra(BatteryManager.EXTRA_BATTERY_LOW, false))?.low)
        assertEquals(true, TabletBattery.read(sticky(15))?.low)
        assertEquals(false, TabletBattery.read(sticky(16))?.low)
        assertEquals(50, TabletBattery.read(sticky(1).putExtra(BatteryManager.EXTRA_SCALE, 2))?.percent)
        assertNull(TabletBattery.read(sticky(0).putExtra(BatteryManager.EXTRA_SCALE, 0))?.percent)
        assertEquals(TabletBattery(null, false, true), TabletBattery.read(sticky(-1), true))
        assertNull(TabletBattery.read(sticky().putExtra(BatteryManager.EXTRA_PRESENT, false)))
        assertNull(TabletBattery.read(sticky().apply { removeExtra(BatteryManager.EXTRA_PLUGGED) }))
    }

    @Test fun localOneShotDefersWhilePrivateAndRearmsAfterPowerOrRecovery() {
        shadowOf(app.getSystemService(ConnectivityManager::class.java)).setActiveNetworkInfo(null)
        SettingsStore(app).save(saved)
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup().windowFocusChanged(true)
        val host = controller.get()
        var allowed = false
        val power = TabletPower(host) { allowed }
        fun dialog() = ShadowDialog.getLatestDialog()?.takeIf { it.isShowing }
        fun idle() = shadowOf(Looper.getMainLooper()).idle()
        try {
            power.update(low)
            assertFalse(power.warned)
            allowed = true
            power.refresh()
            assertEquals(Product.kiosk, power.warned)
            if (!Product.kiosk) {
                assertNull(dialog())
                return
            }
            val first = assertNotNull(dialog())
            power.update(low.copy(percent = 9))
            assertSame(first, dialog())
            assertContains(first.findViewById<TextView>(R.id.batteryDetail).text.toString(), "9%")
            first.findViewById<Button>(R.id.dismissBattery).performClick()
            idle()
            power.stop()
            power.update(low)
            assertNull(dialog())
            power.update(low.copy(plugged = true))
            power.update(low.copy(percent = null))
            val next = assertNotNull(dialog())
            assertEquals(host.getString(R.string.battery_connect), next.findViewById<TextView>(R.id.batteryDetail).text)
            power.update(low.copy(plugged = true))
            idle()
            assertNull(dialog())
            power.update(low)
            assertNotNull(dialog())
            power.update(TabletBattery(80, false, false))
            idle()
            assertNull(dialog())
            assertFalse(power.warned)
            power.update(low)
            assertNotNull(dialog())
            shadowOf(Looper.getMainLooper()).idleFor(61, TimeUnit.SECONDS)
            assertNull(dialog())
            power.refresh()
            assertNull(dialog())
        } finally {
            power.stop()
            controller.pause().stop().destroy()
        }
    }

    @Test fun sharedStatusHasNumericBatteryRegardlessOfChargingOrProduct() {
        val manager = shadowOf(app.getSystemService(BatteryManager::class.java))
        for (charging in listOf(true, false)) {
            manager.setIsCharging(charging)
            for (level in listOf(0, 52, 100)) {
                manager.setIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY, level)
                val status = Status.read(app, saved.copy(reports = true), "Dashboard").fields()
                assertEquals(level, status.get("battery_level"))
                assertEquals(charging, status.get("charging"))
            }
        }
        manager.setIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY, Int.MIN_VALUE)
        assertFalse(Status.read(app, saved.copy(reports = true), "Dashboard").fields().has("battery_level"))
    }

    @Test fun offlineWarningDefersToPinAndDoesNotEnableReporting() {
        shadowOf(app.getSystemService(ConnectivityManager::class.java)).setActiveNetworkInfo(null)
        SettingsStore(app).save(saved)
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup().windowFocusChanged(true)
        val host = controller.get()
        fun advance() = shadowOf(Looper.getMainLooper()).idleFor(2, TimeUnit.SECONDS)
        try {
            advance()
            if (Product.kiosk) {
                host.testPin()
                host.controls()
            }
            val before = ShadowDialog.getLatestDialog()
            app.sendBroadcast(sticky().putExtra(BatteryManager.EXTRA_BATTERY_LOW, true))
            advance()
            assertSame(before, ShadowDialog.getLatestDialog())
            if (Product.kiosk) {
                assertNotNull(before.findViewById<android.view.View>(R.id.kiosk_pin))
                before.cancel()
                advance()
                host.onWindowFocusChanged(true)
                advance()
                val alert = ShadowDialog.getLatestDialog()
                assertNotNull(alert.findViewById<Button>(R.id.dismissBattery))
                app.sendBroadcast(sticky(12, BatteryManager.BATTERY_PLUGGED_AC))
                advance()
                assertFalse(alert.isShowing)
            }
            assertEquals(false, SettingsStore(app).read()?.reports)
        } finally {
            controller.pause().stop().destroy()
        }
    }
}
