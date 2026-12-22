package com.smartqasa.view

import android.content.BroadcastReceiver
import android.content.ContextWrapper
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.PowerManager
import android.provider.Settings
import com.smartqasa.view.mobile.PhoneSensors
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetworkCapabilities
import org.robolectric.shadows.ShadowWifiInfo
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37])
class PhoneSensorsTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val power = PhoneSensorChoices.groups.getValue(R.string.phone_power).keys - "phone_power_save"
    private val radio = PhoneSensorChoices.groups.getValue(R.string.phone_wifi).keys
    private val screen = PhoneSensorChoices.groups.getValue(R.string.phone_screen).keys

    @Test fun powerReadsOneStickySnapshotOnlyWhenSelectedAndNeverRegistersAReceiver() {
        val intent = Intent(Intent.ACTION_BATTERY_CHANGED)
            .putExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_FULL)
            .putExtra(BatteryManager.EXTRA_PLUGGED, BatteryManager.BATTERY_PLUGGED_DOCK)
            .putExtra(BatteryManager.EXTRA_TEMPERATURE, 327)
        var reads = 0
        val source = object : ContextWrapper(app) {
            override fun registerReceiver(receiver: BroadcastReceiver?, filter: IntentFilter): Intent {
                assertNull(receiver)
                assertTrue(filter.hasAction(Intent.ACTION_BATTERY_CHANGED))
                reads++
                return intent
            }
        }
        assertTrue(PhoneSensors.read(source, emptySet()).isEmpty())
        assertTrue(PhoneSensors.read(source, setOf("battery_level", "phone_wifi_ssid", "view_installed")).isEmpty())
        shadowOf(app.getSystemService(PowerManager::class.java)).setIsPowerSaveMode(true)
        assertEquals(mapOf("phone_power_save" to true), PhoneSensors.read(source, setOf("phone_power_save")))
        assertEquals(0, reads)
        assertEquals(mapOf("phone_battery_state" to "full", "phone_charger_type" to "dock",
            "phone_battery_temperature" to 32.7), PhoneSensors.read(source, power))
        assertEquals(1, reads)
        intent.putExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_NOT_CHARGING)
            .putExtra(BatteryManager.EXTRA_PLUGGED, BatteryManager.BATTERY_PLUGGED_WIRELESS)
            .putExtra(BatteryManager.EXTRA_TEMPERATURE, -14)
        assertEquals(mapOf("phone_battery_state" to "not_charging", "phone_charger_type" to "wireless",
            "phone_battery_temperature" to -1.4), PhoneSensors.read(source, power))
        intent.putExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN)
            .putExtra(BatteryManager.EXTRA_PLUGGED, 99).putExtra(BatteryManager.EXTRA_TEMPERATURE, 1001)
        assertTrue(PhoneSensors.read(source, power).isEmpty())
        intent.putExtra(BatteryManager.EXTRA_PLUGGED, 0)
        assertEquals(mapOf("phone_charger_type" to "none"), PhoneSensors.read(source, power))
        intent.putExtra(BatteryManager.EXTRA_PRESENT, false)
        assertTrue(PhoneSensors.read(source, power).isEmpty())
    }

    @Test fun inaccessibleBatteryDoesNotBlockOtherSelections() {
        val source = object : ContextWrapper(app) {
            override fun registerReceiver(receiver: BroadcastReceiver?, filter: IntentFilter): Intent =
                throw SecurityException()
        }
        shadowOf(app.getSystemService(PowerManager::class.java)).setIsPowerSaveMode(false)
        assertEquals(mapOf("phone_power_save" to false), PhoneSensors.read(source, power + "phone_power_save"))
    }

    @Config(sdk = [31, 37])
    @Test fun wifiUsesOnlyTheActiveTransportAndSkipsSentinels() {
        val manager = app.getSystemService(ConnectivityManager::class.java)
        val network = checkNotNull(manager.activeNetwork)
        val wifi = shadowOf(app.getSystemService(WifiManager::class.java))
        wifi.setWifiState(WifiManager.WIFI_STATE_ENABLED)
        fun connect(signal: Int, frequency: Int, speed: Int) {
            val info = ShadowWifiInfo.newInstance()
            shadowOf(info).setRssi(signal)
            shadowOf(info).setFrequency(frequency)
            shadowOf(info).setLinkSpeed(speed)
            val caps = ShadowNetworkCapabilities.newInstance()
            shadowOf(caps).addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            shadowOf(caps).setTransportInfo(info)
            shadowOf(manager).setNetworkCapabilities(network, caps)
        }
        connect(-57, 5180, 433)
        assertEquals(mapOf("phone_wifi_enabled" to true, "phone_wifi_connected" to true,
            "phone_wifi_signal" to -57, "phone_wifi_frequency" to 5180, "phone_wifi_link_speed" to 433),
            PhoneSensors.read(app, radio + setOf("phone_wifi_ssid", "phone_wifi_bssid", "phone_wifi_ip")))
        assertEquals(mapOf("phone_wifi_signal" to -57), PhoneSensors.read(app, setOf("phone_wifi_signal")))
        connect(-127, 0, -1)
        assertEquals(mapOf("phone_wifi_enabled" to true, "phone_wifi_connected" to true), PhoneSensors.read(app, radio))
        val mobile = ShadowNetworkCapabilities.newInstance()
        shadowOf(mobile).addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
        shadowOf(manager).setNetworkCapabilities(network, mobile)
        assertEquals(mapOf("phone_wifi_enabled" to true, "phone_wifi_connected" to false), PhoneSensors.read(app, radio))
        wifi.setWifiState(WifiManager.WIFI_STATE_UNKNOWN)
        assertEquals(mapOf("phone_wifi_connected" to false), PhoneSensors.read(app, radio))
    }

    @Test fun screenSettingsAreScaledAndOutOfRangeValuesAreOmitted() {
        fun display(brightness: Int, auto: Int, timeout: Int, rotation: Int) {
            Settings.System.putInt(app.contentResolver, Settings.System.SCREEN_BRIGHTNESS, brightness)
            Settings.System.putInt(app.contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE, auto)
            Settings.System.putInt(app.contentResolver, Settings.System.SCREEN_OFF_TIMEOUT, timeout)
            Settings.System.putInt(app.contentResolver, Settings.System.ACCELEROMETER_ROTATION, rotation)
        }
        display(128, 0, 120_000, 1)
        assertEquals(mapOf("phone_screen_brightness" to 50, "phone_brightness_auto" to false,
            "phone_screen_timeout" to 120, "phone_rotation_auto" to true), PhoneSensors.read(app, screen))
        display(0, 1, 86_400_000, 0)
        assertEquals(mapOf("phone_screen_brightness" to 0, "phone_brightness_auto" to true,
            "phone_screen_timeout" to 86_400, "phone_rotation_auto" to false), PhoneSensors.read(app, screen))
        display(256, 8, Int.MAX_VALUE, -1)
        assertTrue(PhoneSensors.read(app, screen).isEmpty())
    }

    @Test fun soundReturnsOnlySelectedReadingsUsingTheSamePercentagesAsTheSliders() {
        val audio = app.getSystemService(AudioManager::class.java)
        shadowOf(audio).setStreamMaxVolume(10)
        val streams = mapOf("media" to AudioManager.STREAM_MUSIC, "ring" to AudioManager.STREAM_RING,
            "call" to AudioManager.STREAM_VOICE_CALL, "system" to AudioManager.STREAM_SYSTEM,
            "alarm" to AudioManager.STREAM_ALARM, "notification" to AudioManager.STREAM_NOTIFICATION)
        val expected = mutableMapOf<String, Any>("phone_ringer_mode" to "vibrate", "phone_music_active" to true)
        streams.entries.forEachIndexed { i, (name, stream) ->
            audio.setStreamVolume(stream, i + 2, 0)
            expected["phone_volume_" + name] = (i + 2) * 10
        }
        audio.ringerMode = AudioManager.RINGER_MODE_VIBRATE
        shadowOf(audio).setIsMusicActive(true)
        val sound = PhoneSensorChoices.groups.getValue(R.string.phone_sound).keys
        assertEquals(expected, PhoneSensors.read(app, sound + setOf("volume_system", "phone_volume_assistant")))
        assertEquals(mapOf("phone_volume_media" to 20), PhoneSensors.read(app, setOf("phone_volume_media")))
    }
}
