package com.smartqasa.view

import android.app.job.JobScheduler
import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.core.DisplayMode
import com.smartqasa.view.core.HomeNetwork
import com.smartqasa.view.mobile.SensorCommand
import com.smartqasa.view.mobile.SensorFrequency
import com.smartqasa.view.mobile.SensorPlan
import com.smartqasa.view.mobile.SensorScheduler
import com.smartqasa.view.mobile.SensorSignals
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.Instant
import kotlin.test.*

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37])
class SensorUpdatesTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val home = Configuration(checkNotNull(Dashboard.forSetup("https://home.example.org/portal")),
        DisplayMode(kiosk = Product.kiosk), "sealed", installId = "device", reports = true)

    private fun command(name: String, value: Any = JSONObject.NULL, now: Long = Instant.now().epochSecond) =
        JSONObject().put("kind", "command").put("message", SensorCommand.MESSAGE)
            .put("hass_confirm_id", "a".repeat(32)).put("data", JSONObject().put("command", name)
                .put("value", value).put("issued_at", now))

    @Test fun modesHaveIndependentIntervalsAndDefaults() {
        assertEquals(if (Product.kiosk) SensorFrequency.CHARGING else SensorFrequency.NORMAL,
            SensorPlan.read(app, home).frequency)
        assertEquals(900_000L, SensorFrequency.NORMAL.interval(true))
        assertEquals(900_000L, SensorFrequency.CHARGING.interval(false))
        assertEquals(60_000L, SensorFrequency.CHARGING.interval(true))
        assertEquals(60_000L, SensorFrequency.ALWAYS.interval(false))
        assertFalse(SensorPlan.read(app, home).background)
        SensorPlan.set(app, home, mode = SensorFrequency.CHARGING, background = true)
        val plan = SensorPlan.read(app, home)
        SensorScheduler.recorded(home, 5_000)
        assertEquals(1L, SensorScheduler.remaining(home, plan, true, 64_999))
        assertEquals(0L, SensorScheduler.remaining(home, plan, true, 65_000))
        assertEquals(840_000L, SensorScheduler.remaining(home, plan, false, 65_000))
        assertEquals(0L, SensorScheduler.remaining(home.copy(installId = "other"), plan, false, 65_000))
    }

    @Test fun aHomeCannotEnableBackgroundCollectionOrOverruleSuspension() {
        val signals = SensorSignals()
        val change = command("sensor_update_frequency", "fast_always")
        assertFalse(signals.command(app, home, change, false))
        assertTrue(signals.command(app, home, change, true))
        assertEquals(SensorFrequency.ALWAYS, SensorPlan.read(app, home).frequency)
        assertFalse(SensorPlan.read(app, home).background)
        assertEquals("settings", signals.take(10))
        SensorPlan.set(app, home, background = true)
        assertTrue(signals.command(app, home, command("update_sensors_now"), false))
        signals.request("battery")
        assertEquals("manual", signals.take(20))
        signals.request("charging")
        assertNull(signals.take(21))
        assertEquals("charging", signals.take(5_020))
        val paused = home.copy(reports = false)
        assertFalse(signals.command(app, paused, change, true))
        assertFalse(SensorPlan.read(app, paused).background)
        assertFalse(SensorPlan.read(app, home.copy(credential = "")).background)
        val other = home.copy(installId = "different")
        assertFalse(SensorPlan.read(app, other).background)
        SensorPlan.retain(app, other)
        assertFalse(SensorPlan.read(app, home).background)
    }

    @Test fun localDashboardSharingAloneDoesNotAdvertiseRemoteSensorControls() {
        val site = checkNotNull(Dashboard.forSetup("http://192.168.1.20:8123/portal"))
        val local = Configuration(site, home.display, "sealed", HomeNetwork.wifi("Home"),
            installId = "local", reports = true)
        val report = SensorPlan.read(app, local).fields("startup")
        assertTrue(report.getBoolean("enabled"))
        assertFalse(report.getBoolean("remote"))
        assertFalse(SensorSignals().command(app, local, command("update_sensors_now"), true))
        assertTrue(SensorPlan.read(app, local.copy(localAccess = true)).fields().getBoolean("remote"))
    }

    @Test fun staleCommandsNotificationPayloadsAndUnknownModesAreIgnored() {
        assertNull(SensorCommand.parse(command("sensor_update_frequency", "fastest")))
        assertNull(SensorCommand.parse(command("update_sensors_now", true)))
        assertNull(SensorCommand.parse(command("update_sensors_now", now = 1), 101))
        assertNull(SensorCommand.parse(command("update_sensors_now").put("kind", "notification")))
        assertNull(SensorCommand.parse(command("update_sensors_now").put("hass_confirm_id", "")))
        assertNull(SensorCommand.parse(command("share_location", true)))
        assertNull(SensorCommand.parse(command("update_sensors_now").also {
            it.getJSONObject("data").put("enable", true)
        }))
    }

    @Test @Config(sdk = [29, 37])
    fun scheduledWorkNeedsStatusAndLocalApprovalButNoLocationOrHomeAlerts() {
        val scheduler = app.getSystemService(JobScheduler::class.java)
        SensorScheduler.sync(app, home)
        assertNull(scheduler.getPendingJob(SensorScheduler.JOB))
        SensorPlan.set(app, home, mode = SensorFrequency.ALWAYS, background = true)
        SensorScheduler.sync(app, home)
        val job = assertNotNull(scheduler.getPendingJob(SensorScheduler.JOB))
        assertTrue(job.isPeriodic && job.isPersisted)
        assertEquals(900_000L, job.intervalMillis)
        assertNotNull(job.requiredNetwork)
        assertEquals(home.installId, job.extras.getString("id"))
        SensorScheduler.sync(app, home.copy(reports = false))
        assertNull(scheduler.getPendingJob(SensorScheduler.JOB))
        SensorScheduler.sync(app, home)
        assertNotNull(scheduler.getPendingJob(SensorScheduler.JOB))
        SensorScheduler.sync(app, home.copy(credential = ""))
        assertNull(scheduler.getPendingJob(SensorScheduler.JOB))
    }

    @Test fun raceBeforeSendDiscardsSampleAndNoAdminControlsAreAdvertised() {
        SensorPlan.set(app, home, background = true)
        val plan = SensorPlan.read(app, home)
        val reading = JSONObject().put("battery_level", 63)
        fun finish(live: Configuration) = SensorScheduler.finish(app, home, live, plan, true, "manual", null, reading)
        assertNull(finish(home.copy(reports = false)))
        assertNull(finish(home.copy(installId = "different")))
        val data = assertNotNull(finish(home))
        assertEquals("manual", data.getString("trigger"))
        assertEquals(setOf("battery_level", "last_check_in"),
            data.getJSONObject("sample").keys().asSequence().toSet())
        assertTrue(data.getBoolean("remote"))
        assertEquals(setOf("sample", "trigger", "frequency", "enabled", "remote", "background"),
            data.keys().asSequence().toSet())
        SensorPlan.set(app, home, background = false)
        assertNull(finish(home))
    }

    @Test fun onlyExplicitRejectionCanRetryWithoutPhoneValuesAndConsentIsRechecked() = runBlocking {
        val config = JSONObject().put("sample", JSONObject().put("phone_sensors", JSONObject().put("old", 1))
            .put("charging", true))
        val sent = mutableListOf<JSONObject>()
        assertTrue(SensorScheduler.send(config, { true }) {
            sent.add(it.getJSONObject(SensorPlan.KEY).getJSONObject("sample"))
            sent.size == 2
        })
        assertTrue(sent.first().has("phone_sensors"))
        assertFalse(sent.last().has("phone_sensors"))
        assertTrue(sent.last().getBoolean("charging"))
        var enabled = true
        var calls = 0
        assertFalse(SensorScheduler.send(config, { enabled }) { enabled = false; calls++; false })
        assertEquals(1, calls)
        assertFailsWith<java.io.IOException> {
            SensorScheduler.send(config, { true }) { calls++; throw java.io.IOException() }
        }
        assertEquals(2, calls)
    }
}
