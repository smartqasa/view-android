package com.smartqasa.view

import android.app.job.JobScheduler
import androidx.test.platform.app.InstrumentationRegistry
import com.smartqasa.view.connection.ChannelIO
import com.smartqasa.view.connection.DeviceIdentity
import com.smartqasa.view.connection.ViewProtocol
import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.core.DisplayMode
import com.smartqasa.view.mobile.PushChannel
import com.smartqasa.view.mobile.SensorFrequency
import com.smartqasa.view.mobile.SensorPlan
import com.smartqasa.view.mobile.SensorScheduler
import com.smartqasa.view.mobile.backgroundPermissions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.security.KeyPairGenerator
import java.security.spec.ECGenParameterSpec
import java.time.Instant

/** Empty profile only. Android supplies the measurements and scheduler. The server stays in memory. */
class SensorDeliveryTest {
    private class Home(val id: String) : ChannelIO {
        val replies = Channel<JSONObject>(Channel.UNLIMITED)
        val reports = Channel<JSONObject>(Channel.UNLIMITED)
        override suspend fun read() = replies.receive()
        override fun binary(data: ByteArray) = error("Unexpected binary data")
        override fun close() = Unit
        override fun send(message: JSONObject) {
            val result = JSONObject()
            when (message.getString("type").substringAfterLast('/')) {
                "challenge" -> result.put("nonce", "a".repeat(64)).put("features", JSONArray()
                    .put("device_permissions").put("retain_battery").put("phone_sensors_v2").put(SensorPlan.KEY))
                "open" -> result.put("install_id", id).put("features", JSONArray().put("device_permissions"))
                "report" -> reports.trySend(message).getOrThrow()
                "confirm" -> Unit
                else -> error("Unexpected request")
            }
            replies.trySend(JSONObject().put("type", "result").put("id", message.getInt("id"))
                .put("success", true).put("result", result)).getOrThrow()
        }

        suspend fun command(name: String, value: Any, receipt: Char) {
            val data = JSONObject().put("command", name).put("value", value)
                .put("issued_at", Instant.now().epochSecond)
            val event = JSONObject().put("kind", "command").put("message", "view_sensors")
                .put("hass_confirm_id", receipt.toString().repeat(32)).put("data", data)
            replies.send(JSONObject().put("type", "event").put("id", 2).put("event", event))
        }

        suspend fun sample(trigger: String) {
            val frame = reports.receive()
            assertFalse(frame.has("status") || frame.has("permissions") || frame.has("location"))
            val plan = frame.getJSONObject(SensorPlan.KEY)
            assertEquals(trigger, plan.getString("trigger"))
            val batch = plan.getJSONObject("sample")
            assertTrue(batch.getInt("battery_level") in 0..100)
            assertTrue(batch.get("charging") is Boolean && batch.get("interactive") is Boolean)
            assertFalse(batch.has("phone_sensors"))
        }
    }

    @Test fun scheduledFallbackAndConnectedBackgroundControlsRequireLocalOptIn() = runBlocking {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val prefs = app.getSharedPreferences("sensor_updates", 0)
        val scheduler = app.getSystemService(JobScheduler::class.java)
        fun pending() = scheduler.getPendingJob(SensorScheduler.JOB)
        assumeTrue(SettingsStore(app).unconfigured && prefs.all.isEmpty() && pending() == null)
        val key = DeviceIdentity(KeyPairGenerator.getInstance("EC").apply {
            initialize(ECGenParameterSpec("secp256r1"))
        }.generateKeyPair())
        val home = Configuration(checkNotNull(Dashboard.forSetup("https://demo.invalid")),
            DisplayMode(kiosk = Product.kiosk), "fixture", installId = key.id, reports = true)
        val wire = Home(key.id)
        val protocol = ViewProtocol(wire)
        protocol.open(key, subscribe = true)
        withContext(Dispatchers.Main) {
            try {
                SensorScheduler.sync(app, home)
                assertNull(pending())
                SensorPlan.set(app, home, background = true)
                SensorScheduler.sync(app, home)
                assertEquals(900_000L, checkNotNull(pending()).intervalMillis)
                val push = PushChannel(protocol)
                val reader = launch {
                    while (isActive) check(push.sensors.command(app, home, push.nextConfirmed(), foreground = false))
                }
                val writer = launch { push.backgroundPermissions(app, { home }, secure = true) }
                try {
                    withTimeout(15_000) {
                        val first = wire.reports.receive()
                        assertTrue(first.isNull("status") && first.getBoolean("retain_battery"))
                        assertFalse(first.getJSONObject("permissions").getBoolean("reboot"))
                        assertFalse(first.getJSONObject(SensorPlan.KEY).has("sample"))
                        wire.sample("periodic")
                        wire.command("update_sensors_now", JSONObject.NULL, 'b')
                        wire.sample("manual")
                        wire.command("sensor_update_frequency", "fast_always", 'c')
                        val settings = wire.reports.receive().getJSONObject(SensorPlan.KEY)
                        assertEquals("fast_always", settings.getString("frequency"))
                        wire.sample("settings")
                        assertEquals(SensorFrequency.ALWAYS, SensorPlan.read(app, home).frequency)
                    }
                } finally {
                    reader.cancel()
                    writer.cancel()
                }
            } finally {
                prefs.edit().clear().apply()
                SensorScheduler.sync(app, home)
            }
            assertNull(pending())
        }
    }
}
