package com.smartqasa.view

import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.core.DisplayMode
import com.smartqasa.view.core.HomeNetwork
import com.smartqasa.view.mobile.Status
import com.smartqasa.view.health.HealthSensors
import com.smartqasa.view.sensors.TravelSensors
import kotlinx.coroutines.runBlocking
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.*

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31, 37])
class ExpandedSensorTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val lan = checkNotNull(Dashboard.forSetup("http://192.168.1.11:8123/lovelace"))
    private val trusted = checkNotNull(HomeNetwork.wifi("Home"))
    private val link = "https://example.ui.nabu.casa"
    private val home = Configuration(lan, DisplayMode(), "fixture", trusted, link, "phone",
        reports = true, localAccess = true, phoneSensors = PhoneSensorChoices.allKeys)

    @Test fun distinctKeysAndRegistrationScope() {
        val all = PhoneSensorChoices.allKeys
        assertEquals(145, all.size)
        assertEquals(124, ExtraPhoneSensors.groups.values.sumOf { it.size })
        assertEquals(37, HealthSensors.labels.size)
        assertTrue(HealthSensors.labels.keys.all(PhoneSensorChoices::needsEncryption))
        val store = SettingsStore(context)
        store.save(home)
        val saved = checkNotNull(store.read())
        assertEquals(all, saved.phoneSensors)
        assertEquals(all, saved.copy(reports = false).phoneSensors)
        assertTrue(saved.copy(installId = "other").phoneSensors.isEmpty())
        assertTrue(saved.copy(credential = null).phoneSensors.isEmpty())
        assertEquals(21, PhoneSensorChoices.supported(all, false).size)
        val legacy = Status.read(context, saved, "Dashboard", true).fields()
        assertEquals(21, legacy.getJSONObject("phone_sensors").length())
        assertFalse(legacy.has("phone_sensors_v2"))
        assertFalse(Status.read(context, saved, "Dashboard", false).fields().has("phone_sensors"))
        assertFalse(Status.read(context, saved.copy(reports = false), "Dashboard", true).fields().has("phone_sensors"))
    }

    @Test fun encryptedReportingDoesNotMoveTheDashboardOrEnableOtherReadings() {
        val health = home.copy(phoneSensors = setOf("health_connect_heart_rate"))
        assertEquals(lan.url, health.route(trusted)?.url)
        assertEquals(link, health.deliveryRoute(trusted)?.origin)
        assertEquals(lan.origin, health.copy(reports = false).deliveryRoute(trusted)?.origin)
        assertEquals(lan.origin, health.copy(phoneSensors = setOf("phone_battery_state")).deliveryRoute(trusted)?.origin)
        assertEquals(link, health.route(null)?.origin)
        val packet = Status(88, false, true, false, phoneSensors = mapOf("health_connect_heart_rate" to 67),
            expandedSensors = true).fields()
        assertTrue(packet.getBoolean("phone_sensors_v2"))
        assertEquals(1, packet.getJSONObject("phone_sensors").length())
        assertEquals(67, packet.getJSONObject("phone_sensors").getInt("health_connect_heart_rate"))
    }

    @Test fun missingHealthAndMovementGrantsNeverBlockOtherSelections() = runBlocking {
        val keys = setOf("phone_battery_state", "phone_os_version", "health_connect_heart_rate",
            "phone_detected_activity", "phone_car_speed", "phone_wifi_bssid", "phone_phone_state")
        val keep = ExtraPhoneSensors.permitted(context, keys)
        assertEquals(setOf("phone_battery_state", "phone_os_version"), keep)
        assertTrue(TravelSensors.granted(context, keys).isEmpty())
    }
}
