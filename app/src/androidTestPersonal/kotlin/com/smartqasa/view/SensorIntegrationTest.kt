package com.smartqasa.view

import androidx.test.platform.app.InstrumentationRegistry
import com.smartqasa.view.connection.*
import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.core.DisplayMode
import com.smartqasa.view.mobile.Status
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Optional localhost fixture. No account, registration or permission on the actual phone is used. */
class SensorIntegrationTest {
    @Test fun negotiateAndWithdraw() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val fixture = java.io.File(context.filesDir, "temporary-sensor-lab")
        assumeTrue(android.os.Build.MODEL.contains("sdk", ignoreCase = true) && fixture.exists())
        val access = fixture.readText().trim()
        check(fixture.delete())
        val site = checkNotNull(Dashboard.forSetup("http://127.0.0.1:18553"))
        val home = Configuration(site, DisplayMode())
        val session = Session.guarded(home, site) {}
        runBlocking {
            withTimeout(20_000) {
                val registration = session.enroll(context, site.origin, "Lab phone", access)
                val key = DeviceIdentity.load(context, site.origin, registration.installId)
                session.connected(access) { wire ->
                    val protocol = ViewProtocol(wire)
                    protocol.open(key, true)
                    assertTrue(protocol.offered("phone_sensors_v2"))
                    suspend fun send(status: Any) {
                        val id = protocol.send("report", JSONObject().put("status", status))
                        wire.read().viewResult(id)
                    }
                    send(JSONObject.NULL)
                    val registered = home.copy(credential = "fixture", installId = registration.installId,
                        reports = true).copy(phoneSensors = PhoneSensorChoices.allKeys)
                    val legacy = Status.read(context, registered, "dashboard", true)
                    assertEquals(21, legacy.phoneSensors?.size)
                    val extras = mutableMapOf<String, Any?>().apply { ExtraPhoneSensors.keys.forEach { put(it, null) } }
                    extras["phone_android_auto"] = false
                    extras["phone_detected_activity"] = "walking"
                    extras["health_connect_heart_rate"] = 73
                    extras["phone_geocoded_location"] = "Test address"
                    extras["phone_high_accuracy_mode"] = false
                    val expanded = legacy.copy(expandedSensors = true, phoneSensors = legacy.phoneSensors.orEmpty() + extras)
                    assertEquals(145, expanded.fields().getJSONObject("phone_sensors").length())
                    send(expanded.fields())
                    send(expanded.copy(phoneSensors = emptyMap()).fields())
                    send(JSONObject.NULL)
                }
            }
        }
    }
}
