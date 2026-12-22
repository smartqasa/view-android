package com.smartqasa.view.sensors

import android.Manifest.permission
import android.os.Bundle
import android.telephony.TelephonyManager
import androidx.appcompat.app.AppCompatActivity
import com.smartqasa.view.PhoneSensorChoices
import com.smartqasa.view.mobile.Status
import com.smartqasa.view.mobile.diagnosticText
import kotlinx.coroutines.runBlocking
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Synthetic data only. Never request real permissions, contact a service or scan for devices. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37])
class DeviceSensorsTest {
    class Host : AppCompatActivity() {
        override fun onCreate(state: Bundle?) {
            setTheme(androidx.appcompat.R.style.Theme_AppCompat)
            super.onCreate(state)
            DeviceSensors(this)
        }
    }

    @Test fun eachChoiceHasADistinctKeyAndADisplayName() {
        val entries = DeviceSensors.groups.values.flatMap { it.entries }
        assertEquals(72, entries.size)
        assertEquals(entries.size, entries.distinctBy { it.key }.size)
        assertTrue(entries.all { it.key.matches(Regex("phone_[a-z0-9_]+")) && it.value.isNotBlank() })
        assertFalse(entries.any { it.key in PhoneSensorChoices.keys })
        assertTrue(entries.all { it.key in PhoneSensorChoices.allKeys })
    }

    @Test fun permissionsAreSpecificToTheSelectedReading() {
        assertEquals(listOf(permission.READ_PHONE_STATE), DeviceSensors.required("phone_signal_strength_1"))
        assertEquals(listOf(permission.ACTIVITY_RECOGNITION), DeviceSensors.required("phone_steps"))
        assertEquals(listOf(permission.BLUETOOTH_CONNECT), DeviceSensors.required("phone_bluetooth_connection"))
        assertTrue(permission.BLUETOOTH_SCAN in DeviceSensors.required("phone_beacon_monitor"))
        assertTrue(permission.ACCESS_FINE_LOCATION in DeviceSensors.required("phone_geocoded_location"))
        assertTrue(permission.ACCESS_FINE_LOCATION in DeviceSensors.required("phone_wifi_bssid"))
        for (key in listOf("phone_current_time_zone", "phone_network_type", "phone_internal_storage",
            "phone_wifi_ip_address", "phone_mic_muted", "phone_app_memory")) {
            assertTrue(DeviceSensors.required(key).isEmpty(), key)
        }
        for (key in DeviceSensors.groups.values.flatMap { it.keys }) {
            val permissions = DeviceSensors.required(key)
            assertFalse(permission.ACCESS_BACKGROUND_LOCATION in permissions || permission.RECORD_AUDIO in permissions)
        }
    }

    @Test @Config(sdk = [31, 37])
    fun samplingRequiresForegroundAndSelectionAndExcludesDeniedValues() {
        val app = RuntimeEnvironment.getApplication()
        shadowOf(app).denyPermissions(permission.READ_PHONE_STATE, permission.ACCESS_FINE_LOCATION,
            permission.ACTIVITY_RECOGNITION, permission.BLUETOOTH_CONNECT)
        val requested = setOf("phone_current_time_zone", "phone_app_memory", "phone_not_real",
            "phone_sim_1", "phone_wifi_bssid", "phone_steps", "phone_bluetooth_connection")
        val expected = setOf("phone_current_time_zone", "phone_app_memory")
        assertEquals(expected, runBlocking { DeviceSensors.granted(app, requested) })
        val controller = Robolectric.buildActivity(Host::class.java).setup()
        try {
            val host = controller.get()
            assertTrue(runBlocking { DeviceSensors.read(host, emptySet()) }.isEmpty())
            val sample = runBlocking { DeviceSensors.read(host, requested) }
            assertEquals(expected, sample.keys)
            assertTrue(sample["phone_current_time_zone"] is String)
            assertTrue(sample["phone_app_memory"] is Double)
            controller.pause().stop()
            assertTrue(runBlocking { DeviceSensors.read(host, requested) }.isEmpty())
        } finally {
            controller.destroy()
        }
    }

    @Test fun transientNotificationSourceIsScopedToOneSelectionAndOneWindow() {
        val window = SensorWindow()
        window.removed("ignored")
        assertNull(window.lastRemoved)
        val selected = setOf("phone_last_removed_notification")
        window.retain(selected)
        window.removed("com.example.test")
        assertEquals("com.example.test", window.lastRemoved)
        window.retain(emptySet())
        assertNull(window.lastRemoved)
        window.retain(selected)
        val before = window.epoch
        window.removed("com.example.other")
        window.clear()
        assertNotEquals(before, window.epoch)
        assertFalse(window.wantsRemoval)
        assertNull(window.lastRemoved)
    }

    @Test fun withdrawingAndImmediatelyRestoringAnAddressInvalidatesThePreviousLookup() {
        val window = SensorWindow()
        val keys = setOf("phone_geocoded_location", "phone_public_ip")
        window.retain(keys)
        val first = window.epoch
        window.retain(keys)
        assertEquals(first, window.epoch)
        window.retain(setOf("phone_public_ip"))
        window.retain(keys)
        assertNotEquals(first, window.epoch)
        val restored = window.epoch
        window.clear()
        assertNotEquals(restored, window.epoch)
        assertNull(window.beginSample(restored, keys))
        assertEquals(window.epoch, window.beginSample(window.epoch, keys))
    }

    @Test fun unitsAndMissingHardwareDoNotCreateFictitiousValues() {
        assertEquals(25.0, DeviceSnapshot.percent(1, 4))
        assertEquals(0.0, DeviceSnapshot.percent(0, 4))
        assertNull(DeviceSnapshot.percent(1, 0))
        assertNull(DeviceSnapshot.percent(5, 4))
        assertEquals(-4.2, DeviceSnapshot.watts(4200, -1_000_000))
        assertEquals(2.0, DeviceSnapshot.watts(4000, 500_000))
        assertNull(DeviceSnapshot.watts(4300, Int.MIN_VALUE))
        assertEquals(1.5, gigabytes(1_500_000_000L))
        assertNull(gigabytes(-1))
        assertEquals(5400, HardwareReading.normalize("phone_steps", 5400f))
        assertEquals("closed", HardwareReading.normalize("phone_hinge_status", 0f))
        assertEquals("partially_open", HardwareReading.normalize("phone_hinge_status", 80f))
        assertEquals("open", HardwareReading.normalize("phone_hinge_status", 180f))
        assertNull(HardwareReading.normalize("phone_light", Float.NaN))
        assertNull(HardwareReading.normalize("phone_proximity", -1f))
        assertNull(HardwareReading.normalize("phone_pressure", Float.POSITIVE_INFINITY))
        assertEquals("5G NR", RadioReadings.networkName(TelephonyManager.NETWORK_TYPE_NR))
        assertNull(RadioReadings.networkName(TelephonyManager.NETWORK_TYPE_UNKNOWN))
    }

    @Test fun viewTransmitterIsPassiveAndReportsOnlySupportedHardware() {
        assertEquals("View BLE transmitter", DeviceSensors.groups.getValue("Bluetooth and NFC")["phone_ble_transmitter"])
        assertTrue(DeviceSensors.required("phone_ble_transmitter").isEmpty())
        assertFalse(checkNotNull(BluetoothReadings.transmitterStatus(true)))
        assertNull(BluetoothReadings.transmitterStatus(false))
    }

    @Test fun beaconCountingUsesOnlyBeaconPacketsAndDeduplicatesPowerChanges() {
        assertNull(BluetoothReadings.beaconHash(byteArrayOf(2, 21)))
        assertNull(BluetoothReadings.beaconHash(ByteArray(23)))
        val packet = ByteArray(23).apply { this[0] = 2; this[1] = 21 }
        val first = checkNotNull(BluetoothReadings.beaconHash(packet))
        packet[22] = -46
        assertEquals(first, BluetoothReadings.beaconHash(packet))
        packet[21] = 3
        assertNotEquals(first, BluetoothReadings.beaconHash(packet))
    }

    @Test fun publicIpChecksAcceptOnlyLiteralAddressesAndTextIsBounded() {
        assertEquals("192.0.2.1", SensorWindow.ip("192.0.2.1\n"))
        assertEquals("2001:db8::1", SensorWindow.ip("2001:db8::1"))
        assertNull(SensorWindow.ip("example.org"))
        assertNull(SensorWindow.ip("192.0.2.1:80"))
        assertNull(SensorWindow.ip("999.1.1.1"))
        assertNull(SensorWindow.ip("a".repeat(70)))
        assertEquals("Example", diagnosticText(" \tExample\n"))
        assertNull(diagnosticText("\n"))
        assertEquals(240, diagnosticText("a".repeat(255))?.length)
        assertEquals(239, diagnosticText("a".repeat(239) + "🌲")?.length)
    }

    @Test fun displayTextNeverInvalidatesSiblingReadingsOrAddsAWithdrawnSelection() {
        for ((source, expected) in listOf("München 🌲 東京" to "München 🌲 東京",
            "My\u00a0Wi-Fi" to "My Wi-Fi", "a\u200db" to null, "👩‍💻" to null, "\uD800" to null,
            "\uE000" to null, "\u202e" to null, Double.NaN to null)) {
            val readings = mapOf("phone_wifi_connection" to source, "phone_wifi_signal" to -58)
            val payload = Status(80, true, true, false, phoneSensors = readings)
                .fields().getJSONObject("phone_sensors")
            assertEquals(readings.keys, payload.keys().asSequence().toSet())
            assertEquals(-58, payload.getInt("phone_wifi_signal"))
            if (expected == null) assertTrue(payload.isNull("phone_wifi_connection"))
            else assertEquals(expected, payload.getString("phone_wifi_connection"))
            assertEquals(source, readings["phone_wifi_connection"])
        }
    }
}
