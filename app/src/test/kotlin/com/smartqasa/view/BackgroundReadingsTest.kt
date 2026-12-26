package com.smartqasa.view

import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.PowerManager
import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.core.DisplayMode
import com.smartqasa.view.core.HomeNetwork
import com.smartqasa.view.mobile.BackgroundReadings
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37])
class BackgroundReadingsTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val home = Configuration(checkNotNull(Dashboard.forSetup("https://home.example.org/portal")),
        DisplayMode(kiosk = Product.kiosk), "sealed", installId = "fixture", reports = true)

    @Test @Config(sdk = [29, 37])
    fun sleepingDevicesReportFreshPowerWithoutRenewingForegroundControls() = runBlocking {
        val battery = shadowOf(app.getSystemService(BatteryManager::class.java))
        val power = shadowOf(app.getSystemService(PowerManager::class.java))
        val selected = home.copy(commands = true, remoteAudio = true, remoteDisplay = true, remoteUpdates = true)
        for ((level, charged) in listOf(36 to false, 58 to true)) {
            battery.setIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY, level)
            battery.setIsCharging(charged)
            power.setIsInteractive(false)
            val sample = assertNotNull(BackgroundReadings.read(app, selected, true))
            assertEquals(setOf("battery_level", "charging", "interactive"), sample.keys().asSequence().toSet())
            assertEquals(level, sample.get("battery_level"))
            assertEquals(charged, sample.get("charging"))
            assertFalse(sample.getBoolean("interactive"))
        }
        battery.setIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY, Int.MIN_VALUE)
        power.setIsInteractive(true)
        val sample = assertNotNull(BackgroundReadings.read(app, selected, true))
        assertEquals(setOf("interactive"), sample.keys().asSequence().toSet())
        assertTrue(sample.getBoolean("interactive"))
    }

    @Test fun unregisteredPausedAndUnapprovedLocalHomesCannotSend() = runBlocking {
        val address = checkNotNull(Dashboard.forSetup("http://192.168.1.20:8123/portal"))
        val lan = Configuration(address, home.display, "sealed", HomeNetwork.wifi("Home"),
            installId = "fixture", reports = true)
        assertNull(BackgroundReadings.read(app, home.copy(credential = null), true))
        assertNull(BackgroundReadings.read(app, home.copy(reports = false), true))
        assertNull(BackgroundReadings.read(app, lan, false))
        val sample = assertNotNull(BackgroundReadings.read(app, lan.copy(localAccess = true), false))
        assertNull(BackgroundReadings.recheck(app, lan, false, sample))
        assertNull(BackgroundReadings.recheck(app, home.copy(reports = false), true, sample))
    }

    @Test fun onlyPersonalBuildMayRefreshSelectedPhoneReadingsAndWithdrawalIsImmediate() = runBlocking {
        val selected = home.copy(phoneSensors = setOf("phone_power_save", "phone_wifi_enabled", "phone_not_real"))
        shadowOf(app.getSystemService(PowerManager::class.java)).setIsPowerSaveMode(true)
        shadowOf(app.getSystemService(WifiManager::class.java)).setWifiState(WifiManager.WIFI_STATE_ENABLED)
        val sample = assertNotNull(BackgroundReadings.read(app, selected, true))
        if (Product.kiosk) {
            assertFalse(sample.has("phone_sensors"))
            sample.put("phone_sensors", JSONObject().put("phone_power_save", true))
        } else {
            val values = sample.getJSONObject("phone_sensors")
            assertEquals(setOf("phone_wifi_enabled", "phone_power_save"), values.keys().asSequence().toSet())
            assertTrue(values.getBoolean("phone_wifi_enabled"))
            assertTrue(values.getBoolean("phone_power_save"))
            val fewer = selected.copy(phoneSensors = setOf("phone_power_save"))
            BackgroundReadings.recheck(app, fewer, true, sample)
            assertEquals(setOf("phone_power_save"), values.keys().asSequence().toSet())
        }
        assertFalse(assertNotNull(BackgroundReadings.recheck(app, home, true, sample)).has("phone_sensors"))
    }
}
