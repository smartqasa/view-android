package com.smartqasa.view

import android.Manifest
import android.app.NotificationManager
import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.core.DisplayMode
import com.smartqasa.view.kiosk.Sound
import com.smartqasa.view.mobile.AlertOptions
import com.smartqasa.view.mobile.Command
import com.smartqasa.view.mobile.ConnectionMode
import com.smartqasa.view.mobile.ConnectionPolicy
import com.smartqasa.view.mobile.Gate
import com.smartqasa.view.mobile.NotificationCommands
import com.smartqasa.view.mobile.Outcome
import com.smartqasa.view.mobile.Request
import com.smartqasa.view.mobile.SensorPlan
import com.smartqasa.view.mobile.SensorSignals
import com.smartqasa.view.mobile.TrackingState
import java.time.Instant
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37])
class NotificationCommandsTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val manager get() = app.getSystemService(NotificationManager::class.java)
    private val home = Configuration(checkNotNull(Dashboard.forSetup("https://ha.example.org")),
        DisplayMode(kiosk = Product.kiosk), "sealed", installId = "device", reports = true,
        remoteAudio = true, remoteDisplay = true)
    private val sensors = SensorSignals()
    private val received = mutableListOf<Request>()
    private val now get() = Instant.now().epochSecond
    private val receipt = "a".repeat(32)

    @BeforeTest fun register() {
        SettingsStore(app).save(home)
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        shadowOf(manager).setNotificationsEnabled(true)
        AlertOptions(app).set(home, "messages", true)
    }

    private fun command(name: String, vararg fields: Pair<String, Any>) =
        JSONObject().put("kind", "notification").put("message", name).put("device_command", true)
            .put("issued_at", now).put("hass_confirm_id", receipt)
            .put("data", JSONObject().apply { for ((key, value) in fields) put(key, value) })

    private fun send(event: JSONObject, current: Configuration = home, foreground: Boolean = true) =
        runBlocking {
            NotificationCommands.receive(app, current, event, foreground, sensors) {
                received.add(it)
                Outcome.APPLIED
            }
        }

    @Test fun requestsUseCurrentConsentAndDoNotPostAnAlertOrEnableCollection() {
        val event = command("command_update_sensors", "priority" to "high", "ttl" to 0)
        assertEquals("blocked", send(event, foreground = false))
        assertEquals("blocked", send(event, home.copy(reports = false)))
        assertEquals("command_accepted", send(event))
        assertEquals("manual", sensors.take(10))
        assertEquals("blocked", send(command("request_location_update")))
        assertEquals("blocked", send(command("command_high_accuracy_mode", "command" to "force_on")))
        assertEquals("blocked", send(command("command_persistent_connection", "persistent" to "always")))
        SensorPlan.set(app, home, background = true)
        assertEquals("command_accepted", send(event, foreground = false))
        assertEquals("manual", sensors.take(10000))
        AlertOptions(app).set(home, "messages", false)
        assertEquals("blocked", send(event))
        assertTrue(received.isEmpty())
        assertTrue(shadowOf(manager).allNotifications.isEmpty())
    }

    @Test fun companionCommandsRequireFeatureConsentEvenWithNotificationsEnabled() {
        val mode = command("command_persistent_connection", "persistent" to "always")
        assertEquals("blocked", send(mode))
        ConnectionPolicy.allowCommands(app, home, true)
        assertEquals("command_accepted", send(mode))
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals(ConnectionMode.ALWAYS, ConnectionPolicy.read(app, home))

        val current = home.copy(shareLocation = true)
        SettingsStore(app).save(current)
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        val state = TrackingState(app, current)
        state.prefs.edit().putString("registration", state.registration).commit()
        val interval = command("command_high_accuracy_mode", "command" to "high_accuracy_set_update_interval",
            "high_accuracy_update_interval" to 15, "priority" to "high", "ttl" to 0, "confirmation" to true)
        assertEquals("blocked", send(command("request_location_update"), current))
        assertEquals("blocked", send(interval, current))
        assertEquals(5, state.interval)
        state.prefs.edit().putBoolean("remote", true).commit()
        assertEquals("command_accepted", send(interval, current))
        assertEquals(15, state.interval)
        assertTrue(received.isEmpty())
    }

    @Test fun invalidAndUnmarkedRequestsCannotExecute() {
        fun valid() = command("command_screen_brightness_level", "command" to 130)
        for (event in listOf(
                valid().put("device_command", false), valid().put("kind", "command"),
                valid().put("formatted", true), valid().put("issued_at", now - 60),
                valid().put("hass_confirm_id", ""), valid().apply { remove("device_command") },
                command("command_screen_on", "extra" to "arbitrary"),
                command("command_update_sensors", "command" to true),
                command("command_volume_level", "command" to true, "media_stream" to "music_stream"),
                command("command_screen_brightness_level", "command" to 0, "ttl" to 1).put("issued_at", now - 5)
            )) assertEquals("failed", send(event))
        assertEquals("unsupported", send(command("command_reboot")))
        assertEquals("unsupported", send(command("command_activity")))
        assertTrue(received.isEmpty())
    }

    @Test fun tabletChangesNeedTheirOwnGrantAndTheForeground() {
        val volume = command("command_volume_level", "command" to 4, "media_stream" to "music_stream")
        val blocked = if (Product.kiosk) "blocked" else "unsupported"
        assertEquals(blocked, send(volume, home.copy(remoteAudio = false)))
        assertEquals(blocked, send(volume, foreground = false))
        assertEquals(blocked, send(command("command_screen_on"), home.copy(remoteDisplay = false)))
        assertEquals(blocked, send(volume, home.copy(reports = false)))
        if (!Product.kiosk) assertEquals("unsupported", send(volume))
        assertTrue(received.isEmpty())
    }

    @Test fun companionUnitsAndReplayProtectionAreIndependentOfPercentSliders() {
        assumeTrue(Product.kiosk)
        val gate = Gate(app.getSharedPreferences("notification-request", 0))
        val volume = command("command_volume_level", "command" to 5, "media_stream" to "music_stream")
        assertEquals("command_accepted", send(volume))
        val first = received.single()
        assertEquals(Request(Command.VOLUME, receipt, 5, Sound.MEDIA, volumeSteps = true), first)
        assertEquals(first, gate.acceptNotification(first, now, home))
        assertNull(gate.acceptNotification(first, now, home))
        assertNull(gate.acceptNotification(first.copy(command = Command.REBOOT), now, home))
        assertEquals("command_accepted", send(command("command_volume_level",
            "command" to 250, "media_stream" to "alarm_stream")))
        assertEquals(Sound.ALARM, received.last().channel)
        assertEquals(250, received.last().value)
        assertEquals("unsupported", send(command("command_volume_level",
            "command" to 5, "media_stream" to "not_an_audio_stream")))
        for ((raw, percent) in listOf(0 to 1, 128 to 50, 255 to 100)) {
            assertEquals("command_accepted", send(command("command_screen_brightness_level", "command" to raw)))
            assertEquals(Request(Command.BRIGHTNESS, receipt, percent), received.last())
        }
        assertEquals("command_accepted", send(command("command_screen_on", "command" to "keep_screen_on")))
        assertEquals(Request(Command.SCREEN_ON, receipt, 1), received.last())
        assertEquals("command_accepted", send(command("command_screen_on")))
        assertEquals(Request(Command.SCREEN_ON, receipt), received.last())
    }
}
