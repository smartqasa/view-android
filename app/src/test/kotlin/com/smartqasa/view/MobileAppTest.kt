package com.smartqasa.view

import com.smartqasa.view.assist.Pipeline
import com.smartqasa.view.browser.Problem
import com.smartqasa.view.connection.ConnectionFailure
import com.smartqasa.view.connection.FrontendAuth
import com.smartqasa.view.connection.FrontendAuth.Request
import com.smartqasa.view.connection.HomeAssistant
import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.core.DisplayMode
import com.smartqasa.view.mobile.Command
import com.smartqasa.view.mobile.Diagnostics
import com.smartqasa.view.mobile.Gate
import com.smartqasa.view.mobile.ManagedDevice
import com.smartqasa.view.mobile.Status
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37])
class MobileAppTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val site = checkNotNull(Dashboard.forSetup("https://example.org/"))
    private val store get() = SettingsStore(app)

    @Test fun identityIsStableAcrossModeChangesAndDistinctPerServer() {
        val first = store.installationId(site.origin)
        store.save(Configuration(site, DisplayMode(kiosk = true)))
        assertEquals(first, SettingsStore(app).installationId(site.origin))
        assertNotEquals(first, store.installationId("https://another.example.org"))
        assertFalse(checkNotNull(store.read()).commands)
    }

    @Test fun codeExchangeVerifiesServerAndRegistersTheSameDeviceOnRetry() {
        MockWebServer().use { server ->
            server.start()
            fun reply(body: String, status: Int = 200) {
                server.enqueue(MockResponse.Builder().code(status).body(body).build())
            }
            val local = checkNotNull(Dashboard.forSetup("http://127.0.0.1:" + server.port))
            val api = HomeAssistant(local) {} // Isolated loopback fixture.
            reply("""{"access_token":"fixture","refresh_token":"only-test-data","expires_in":1800}""")
            reply("""{"version":"2026.12","components":["mobile_app"]}""")
            val grant = api.authorize("synthetic code")
            assertTrue(grant.canRegister)
            assertEquals("/auth/token", server.takeRequest().url.encodedPath)
            assertEquals("Bearer fixture", server.takeRequest().headers["Authorization"])
            reply("{}", 503)
            assertEquals(Problem.REGISTRATION, assertFailsWith<ConnectionFailure> {
                api.register(grant, "Hall", store.installationId(local.origin))
            }.problem)
            assertNull(store.read())
            val first = server.takeRequest()
            assertEquals("/api/mobile_app/registrations", first.url.encodedPath)
            val registration = JSONObject(checkNotNull(first.body).utf8())
            assertEquals("com.smartqasa.view", registration.getString("app_id"))
            assertEquals("Hall", registration.getString("device_name"))
            assertEquals(BuildConfig.VERSION_NAME, registration.getString("app_version"))
            assertTrue(registration.getJSONObject("app_data").getBoolean("push_websocket_channel"))
            reply("""{"webhook_id":"fixture_hook_identifier","remote_ui_url":"https://example.ui.nabu.casa"}""", 201)
            val retried = api.register(grant, "Hall", store.installationId(local.origin))
            assertEquals("https://example.ui.nabu.casa", retried.remote)
            assertEquals(registration.getString("device_id"),
                JSONObject(checkNotNull(server.takeRequest().body).utf8()).getString("device_id"))
            reply("""{"access_token":"fixture","refresh_token":"only-test-data","expires_in":1800}""")
            reply("""{"version":"2026.12","components":[]}""")
            assertFalse(api.authorize("again").canRegister)
            reply("{}", 400)
            assertEquals(Problem.SESSION, assertFailsWith<ConnectionFailure> { api.authorize("invalid") }.problem)
            assertNull(store.read())
        }
    }

    @Test fun disabledSensorsAreSkippedAndReenabledWithoutReregistering() {
        val entities = JSONObject()
        val batches = mutableListOf<Set<String>>()
        val registrations = mutableListOf<String>()
        val mock = Diagnostics { type, data ->
            when (type) {
                "get_config" -> JSONObject().put("entities", entities)
                "register_sensor" -> {
                    val item = data as JSONObject
                    val id = item.getString("unique_id")
                    registrations += id
                    entities.put(id, JSONObject().put("disabled", false))
                    assertEquals("diagnostic", item.getString("entity_category"))
                    JSONObject().put("success", true)
                }
                "update_sensor_states" -> {
                    val array = data as JSONArray
                    val ids = (0 until array.length()).map { array.getJSONObject(it).getString("unique_id") }.toSet()
                    batches.add(ids)
                    JSONObject().apply { ids.forEach { put(it, JSONObject().put("success", true)) } }
                }
                else -> error("Unexpected request")
            }
        }
        val sample = Status(55, true, true, false)
        mock.report(sample)
        entities.getJSONObject("charging").put("disabled", true)
        mock.report(sample.copy(kiosk = true))
        entities.getJSONObject("charging").put("disabled", false)
        mock.report(sample.copy(interactive = false))
        assertEquals(7, registrations.size)
        assertEquals(setOf("battery_level", "charging", "interactive", "last_check_in", "display_mode",
            "dashboard_capture", "view_remote_maintenance"), batches[0])
        assertEquals(batches[0] - "charging", batches[1])
        assertEquals(batches[0], batches[2])
        assertEquals(5, sample.copy(battery = null, charging = null).sensors().size)
        for (kiosk in listOf(false, true)) for (permission in listOf(false, true)) {
            val sensor = sample.copy(kiosk = kiosk, maintenance = permission).sensors()
                .single { it.getString("unique_id") == "view_remote_maintenance" }
            assertEquals("binary_sensor", sensor.getString("type"))
            assertEquals(kiosk && permission, sensor.getBoolean("state"))
        }
    }

    @Test fun onlyExplicitFreshCommandsCanPassThePersistentGate() {
        val prefs = app.getSharedPreferences("gate-test", 0)
        val gate = Gate(prefs)
        fun event(action: String, id: String, issued: Long) = JSONObject().put("message", "view_maintenance")
            .put("data", JSONObject().put("command", action).put("request_id", id).put("issued_at", issued))
        val start = 1_800_000_000L
        val restart = event("restart", "fixture_1", start)
        assertNull(gate.accept(event("open_url", "fixture_0", start), start))
        assertNull(gate.accept(event("reboot", "fixture_3", start - 70), start))
        assertNull(gate.accept(event("reboot", "fixture_3", start + 20), start))
        assertEquals(Command.RESTART, gate.accept(restart, start)?.command)
        assertNull(Gate(prefs).accept(restart, start + 12))
        assertEquals(Command.CLEAR_CACHE, gate.accept(event("clear_cache", "fixture_2", start), start + 15)?.command)
        assertNull(gate.accept(event("reboot", "fixture_3", start), start + 16))
        assertEquals(Command.REBOOT, gate.accept(event("reboot", "fixture_3", start), start + 30)?.command)
        assertNull(gate.accept(event("reboot", "fixture_4", start), start + 50))
        assertFalse(ManagedDevice(app).canReboot())
    }

    @Test fun assistUsesPreferredPipelineKeepsConversationAndFramesSyntheticAudio() {
        val text = Pipeline.start("test", "thread", true)
        assertEquals("intent", text.getString("end_stage"))
        assertEquals("thread", text.getString("conversation_id"))
        assertFalse(text.has("pipeline"))
        assertEquals("test", text.getJSONObject("input").getString("text"))
        val voice = Pipeline.start(null, null, true)
        assertEquals("stt", voice.getString("start_stage"))
        assertEquals(16000, voice.getJSONObject("input").getInt("sample_rate"))
        assertEquals("tts", voice.getString("end_stage"))
        assertEquals("intent", Pipeline.start(null, null, false).getString("end_stage"))
        assertContentEquals(byteArrayOf(9, 0, 1, 2, 3), Pipeline.audio(9, byteArrayOf(0, 1, 2, 3)))
        assertContentEquals(byteArrayOf(9), Pipeline.audio(9))
        assertFailsWith<IllegalArgumentException> { Pipeline.audio(-1) }
        assertTrue(Pipeline.canSpeak(JSONObject(
            """{"preferred_pipeline":"x","pipelines":[{"id":"x","tts_engine":"sample"}]}""")))
        assertFalse(Pipeline.canSpeak(JSONObject()))
        assertEquals("Done", Pipeline.reply(JSONObject(
            """{"response":{"speech":{"plain":{"speech":"Done"}}}}""")))
        assertNull(Pipeline.speechUrl(site, "https://other.example.org/api/tts_proxy/example"))
        assertNull(Pipeline.speechUrl(site, "/api/config"))
        assertEquals(site.origin + "/api/tts_proxy/sample", Pipeline.speechUrl(site, "/api/tts_proxy/sample"))
    }

    @Test fun frontendCanNegotiateCapabilitiesBeforeAskingForAToken() {
        for (id in listOf(1, 42)) {
            val request = FrontendAuth.request("""{"type":"externalBus","payload":{"type":"config/get","id":$id}}""")
            check(request is Request.Capabilities)
            val response = JSONObject(request.reply())
            assertEquals(1, response.length())
            val message = response.getJSONObject("bus")
            assertEquals(id, message.getInt("id"))
            assertEquals("result", message.getString("type"))
            assertTrue(message.getBoolean("success"))
            val capabilities = message.getJSONObject("result")
            assertEquals(1, capabilities.length())
            assertTrue(capabilities.getBoolean("hasAssist"))
        }
        assertEquals(Request.Refresh, FrontendAuth.request("""{"type":"getExternalAuth","payload":{"callback":"externalAuthSetToken"}}"""))
    }

    @Test fun frontendAssistCanOnlyOpenTheDialog() {
        fun show(options: String) = FrontendAuth.request(
            """{"type":"externalBus","payload":{"id":8,"type":"assist/show","payload":$options}}""")
        assertEquals(Request.ShowAssist(null), FrontendAuth.request(
            """{"type":"externalBus","payload":{"id":8,"type":"assist/show"}}"""))
        assertEquals(Request.ShowAssist(null), show("""{"pipeline_id":"preferred","start_listening":false}"""))
        assertEquals(Request.ShowAssist(null), show("""{"pipeline_id":"last_used","start_listening":true}"""))
        assertEquals(Request.ShowAssist("test-one"), show("""{"pipeline_id":"test-one"}"""))
        assertNull(show("""{"prompt":"test","submit":true}"""))
        assertNull(show("""{"pipeline_id":"https://example.org"}"""))
        assertNull(show("""{"start_listening":"true"}"""))
        assertNull(show("[]"))
        assertNull(FrontendAuth.request("""{"type":"assist/show","payload":{"id":1}}"""))
    }

    @Test fun frontendIgnoresObsoleteDockVisibilityMessages() {
        for (visible in listOf(true, false)) {
            assertNull(FrontendAuth.request("""{"type":"assistDock","payload":{"visible":$visible}}"""))
        }
    }

    @Test fun explicitAssistPipelineControlsBothTheRunAndSpeechSelection() {
        val list = JSONObject("""{"preferred_pipeline":"a","pipelines":[{"id":"a"},{"id":"b","tts_engine":"example"}]}""")
        assertFalse(Pipeline.canSpeak(list))
        assertTrue(Pipeline.canSpeak(list, "b"))
        assertFalse(Pipeline.canSpeak(list, "missing"))
        assertEquals("b", Pipeline.start("test", null, false, "b").getString("pipeline"))
        assertEquals("b", Pipeline.start(null, null, true, "b").getString("pipeline"))
    }

    @Test fun frontendRejectsInvalidBusMessagesAndDeviceCommands() {
        for (id in listOf("null", "0", "-1", "1.5", "true", "\"1\"", "2147483648")) {
            assertNull(FrontendAuth.request("""{"type":"externalBus","payload":{"type":"config/get","id":$id}}"""))
        }
        assertNull(FrontendAuth.request("""{"type":"externalBus","payload":{"type":"config/get"}}"""))
        assertNull(FrontendAuth.request("""{"type":"externalBus","payload":{"type":"restart","id":1}}"""))
        assertNull(FrontendAuth.request("""{"type":"externalBus","payload":{"type":"config/get","id":1}}""" + " ".repeat(2048)))
    }

    @Test fun frontendAcceptsOnlyFixedCallbackNames() {
        assertEquals(Request.Revoke, FrontendAuth.request("""{"type":"revokeExternalAuth","payload":{"callback":"externalAuthRevokeToken"}}"""))
        assertNull(FrontendAuth.request("""{"type":"getExternalAuth","payload":{"callback":"other"}}"""))
        assertNull(FrontendAuth.request("""{"type":"restart"}"""))
    }
}
