package com.smartqasa.view

import android.Manifest.permission
import android.location.LocationManager
import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.core.DisplayMode
import com.smartqasa.view.core.HomeNetwork
import com.smartqasa.view.health.HealthSensors
import com.smartqasa.view.mobile.BackgroundReadings
import com.smartqasa.view.sensors.DeviceSensors
import com.smartqasa.view.sensors.MovementReceiver
import com.smartqasa.view.sensors.TravelSensors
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
import kotlin.test.assertSame
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37])
class PassivePhoneReadingsTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val home = Configuration(checkNotNull(Dashboard.forSetup("http://192.168.1.22:8123/portal")),
        DisplayMode(), "sealed", HomeNetwork.wifi("Home"), "https://example.ui.nabu.casa", "fixture",
        reports = true, localAccess = true)

    @Test fun backgroundInventoryExcludesEveryForegroundOnlyProvider() {
        val supported = PhoneSensorChoices.keys + DeviceSensors.passive + ExtraPhoneSensors.accuracy.keys
        val foreground = HealthSensors.labels.keys + TravelSensors.keys + setOf(
            "phone_geocoded_location", "phone_public_ip", "phone_beacon_monitor", "phone_hinge_status",
            "phone_light", "phone_pressure", "phone_proximity", "phone_steps", "phone_last_used_app",
            "phone_last_removed_notification",
        )
        assertEquals(85, supported.size)
        assertTrue("phone_last_update_trigger" in supported)
        assertEquals(60, foreground.size)
        assertEquals(PhoneSensorChoices.allKeys - foreground, supported)
    }

    @Test fun onlyPassiveReadingsRunWithoutAnActivityOrLocationSharing() = runBlocking {
        shadowOf(app).grantPermissions(permission.ACCESS_COARSE_LOCATION, permission.ACCESS_FINE_LOCATION,
            permission.ACCESS_BACKGROUND_LOCATION, permission.BLUETOOTH_SCAN, permission.ACTIVITY_RECOGNITION)
        val passive = setOf("phone_current_time_zone", "phone_app_memory", "phone_high_accuracy_mode",
            "phone_high_accuracy_update_interval", "phone_network_type")
        val excluded = setOf("phone_last_update_trigger", "phone_geocoded_location", "phone_public_ip",
            "phone_car_speed", "phone_detected_activity", "phone_steps", "phone_last_removed_notification",
            "phone_light", "phone_beacon_monitor", "health_connect_heart_rate")
        val selected = home.copy(phoneSensors = passive + excluded)
        assertEquals(passive + excluded, selected.phoneSensors)
        // A foreground host can coexist with an in-flight job. Neither an existing
        // window nor any of its listeners belongs to the background sampler.
        val before = DeviceSensors.visible
        val epoch = before?.epoch
        val listeners = MovementReceiver.subscriptions.toMap()
        val sample = assertNotNull(BackgroundReadings.read(app, selected, true))
        assertEquals(passive, sample.getJSONObject("phone_sensors").keys().asSequence().toSet())
        assertFalse(sample.getJSONObject("phone_sensors").getBoolean("phone_high_accuracy_mode"))
        assertEquals(listeners, MovementReceiver.subscriptions)
        assertSame(before, DeviceSensors.visible)
        assertEquals(epoch, before?.epoch)
    }

    @Test fun sensitiveValuesRequireAnEncryptedRouteAndCurrentAndroidAccess() = runBlocking {
        val permissions = shadowOf(app)
        permissions.grantPermissions(permission.BLUETOOTH_CONNECT, permission.ACCESS_FINE_LOCATION,
            permission.ACCESS_COARSE_LOCATION, permission.READ_PHONE_STATE)
        permissions.denyPermissions(permission.ACCESS_BACKGROUND_LOCATION)
        shadowOf(app.getSystemService(LocationManager::class.java)).setLocationEnabled(true)
        assertFalse(DeviceSensors.backgroundAllowed(app, "phone_wifi_connection"))
        permissions.grantPermissions(permission.ACCESS_BACKGROUND_LOCATION)
        assertTrue(DeviceSensors.backgroundAllowed(app, "phone_wifi_connection"))
        val selected = home.copy(phoneSensors = setOf("phone_bluetooth_connection", "phone_wifi_connection",
            "phone_phone_state", "phone_wifi_ip_address", "phone_bluetooth_state", "phone_os_version"))
        fun values() = JSONObject().put("phone_sensors", JSONObject().apply {
            put("phone_bluetooth_connection", 1)
            put("phone_bluetooth_state", true)
            put("phone_wifi_connection", "Test")
            put("phone_phone_state", "idle")
            put("phone_wifi_ip_address", "192.0.2.42")
            put("phone_os_version", "17")
        })
        fun allowed(secure: Boolean) =
            assertNotNull(BackgroundReadings.recheck(app, selected, secure, values()))
                .getJSONObject("phone_sensors").keys().asSequence().toSet()
        assertEquals(selected.phoneSensors, allowed(secure = true))
        assertEquals(setOf("phone_bluetooth_state", "phone_os_version"), allowed(secure = false))
        permissions.denyPermissions(permission.BLUETOOTH_CONNECT, permission.ACCESS_BACKGROUND_LOCATION,
            permission.READ_PHONE_STATE)
        assertEquals(setOf("phone_os_version", "phone_wifi_ip_address"), allowed(secure = true))
        val sample = assertNotNull(BackgroundReadings.read(app, selected, false))
        assertEquals(setOf("phone_os_version"), sample.getJSONObject("phone_sensors").keys().asSequence().toSet())
    }
}
