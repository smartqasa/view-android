package com.smartqasa.view

import com.smartqasa.view.assist.Pipeline
import com.smartqasa.view.browser.Problem
import com.smartqasa.view.connection.ConnectionFailure
import com.smartqasa.view.connection.FrontendAuth
import com.smartqasa.view.connection.FrontendAuth.Request
import com.smartqasa.view.connection.HomeAssistant
import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.core.DisplayMode
import com.smartqasa.view.kiosk.PortalVolume
import com.smartqasa.view.kiosk.PortalClock
import com.smartqasa.view.kiosk.Sound
import com.smartqasa.view.mobile.Command
import com.smartqasa.view.connection.*
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import kotlinx.coroutines.runBlocking
import com.smartqasa.view.mobile.Gate
import com.smartqasa.view.mobile.BackgroundPermissions
import com.smartqasa.view.mobile.DevicePermissions
import com.smartqasa.view.mobile.PERMISSION_INTERVAL
import com.smartqasa.view.mobile.ManagedDevice
import com.smartqasa.view.mobile.PushChannel
import com.smartqasa.view.mobile.Status
import com.smartqasa.view.mobile.wantsDelivery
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
class ViewProtocolTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val site = checkNotNull(Dashboard.forSetup("https://example.org/"))
    private val store get() = SettingsStore(app)

    @Test fun oldAndRemovedIdentitiesNeverCarryOverWhileLoginAndLocalPreferencesSurvive() {
        val config = Configuration(site, DisplayMode(kiosk = true), "credential", reports = true,
            remoteDisplay = true, remoteAudio = true, commands = true, shareLocation = true, beta = true)
        store.save(config)
        val prefs = app.getSharedPreferences("view", 0)
        prefs.edit().putString("webhook", "old").apply()
        val before = checkNotNull(store.read())
        assertFalse(before.registered || before.commands || before.remoteDisplay || before.shareLocation)
        assertTrue(before.reports && before.beta == Product.managed && before.display.kiosk)
        val registration = config.copy(installId = "first")
        assertFalse(registration.controlsEnabled)
        val connected = registration.copy(remoteDisplay = true, remoteAudio = true)
        store.save(connected)
        assertFalse(prefs.contains("webhook"))
        assertEquals(Product.kiosk, checkNotNull(store.read()).controlsEnabled)
        store.revoke("first")
        store.save(connected) // a late preferences callback
        val removed = checkNotNull(store.read())
        assertFalse(removed.registered || removed.commands || removed.remoteAudio || removed.shareLocation)
        assertEquals("credential", removed.credential)
        store.save(removed.copy(installId = "next"))
        assertTrue(checkNotNull(store.read()).registered)
        assertFalse(checkNotNull(store.read()).controlsEnabled)
        assertTrue(store.revoked("first"))
    }

    @Test fun ordinaryCodeExchangeDoesNotDependOnAnyOtherIntegration() {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse.Builder().body("""{"access_token":"fixture","refresh_token":"test","expires_in":1800}""").build())
            server.enqueue(MockResponse.Builder().body("""{"version":"2026.12","components":[]}""").build())
            val local = checkNotNull(Dashboard.forSetup("http://127.0.0.1:" + server.port))
            val api = HomeAssistant(local) {}
            val grant = api.authorize("test")
            assertEquals("fixture", grant.access)
            assertEquals(2, server.requestCount)
            assertTrue(grant.dashboardOnly)
            server.enqueue(MockResponse.Builder().body("""{"access_token":"renewed","expires_in":1800}""").build())
            assertEquals("renewed", api.refresh(grant.refresh).getString("access_token"))
            val requests = List(3) { server.takeRequest() }
            assertEquals(listOf("/auth/token", "/api/config", "/auth/token"), requests.map { it.url.encodedPath })
            val client = "client_id=https%3A%2F%2Fwww.smartqasa.com"
            assertEquals("grant_type=authorization_code&code=test&$client", requests.first().body?.utf8())
            assertEquals("grant_type=refresh_token&refresh_token=test&$client", requests.last().body?.utf8())
        }
    }

    @Test fun legacyServerGetsVersionAndDeviceDetailsOnlyOnExplicitEnrollment() = runBlocking {
        val pair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
        val key = DeviceIdentity(pair)
        assertTrue(key.id.matches(Regex("[0-9a-f]{64}")))
        assertFailsWith<IllegalArgumentException> { key.proof("bad", false) }
        val nonce = "ab".repeat(32)
        for (enroll in listOf(true, false)) {
            val sent = mutableListOf<JSONObject>()
            val wire = object : ChannelIO {
                override fun close() = Unit
                override fun binary(data: ByteArray) = error("Unexpected binary")
                override fun send(message: JSONObject) { sent.add(message) }
                override suspend fun read() = JSONObject().put("type", "result").put("success", true)
                    .put("id", sent.size).put("result", when (sent.size) {
                        1 -> JSONObject().put("nonce", nonce)
                        2 -> JSONObject().put("install_id", key.id)
                        else -> JSONObject()
                    })
            }
            val protocol = ViewProtocol(wire)
            protocol.open(key, false, if (enroll) "Hall" else null)
            val open = sent[1]
            assertEquals(enroll, open.getBoolean("enroll"))
            assertFalse(open.getBoolean("subscribe"))
            for (field in listOf("name", "manufacturer", "platform", "model", "os_version", "app_version"))
                assertEquals(enroll, open.has(field))
            if (enroll) assertEquals(BuildConfig.VERSION_NAME, open.getString("app_version"))
            assertContentEquals(pair.public.encoded, Base64.getDecoder().decode(open.getString("public_key")))
            val purpose = if (enroll) "enroll" else "open"
            assertTrue(Signature.getInstance("SHA256withECDSA").run {
                initVerify(pair.public)
                update("smartqasa_view/v1:$nonce:$purpose".toByteArray())
                verify(Base64.getDecoder().decode(open.getString("signature")))
            })
            protocol.report(JSONObject().put("status", JSONObject.NULL))
            assertEquals(listOf("challenge", "open", "report").map { VIEW_API + it }, sent.map { it.getString("type") })
            assertTrue(sent[2].isNull("status") && sent[2].has("status") && !sent[2].has("location"))
        }
    }

    private class OpenWire(
        val installId: String, val features: JSONArray, val rejection: String? = null,
    ) : ChannelIO {
        val sent = mutableListOf<JSONObject>()
        override fun close() = Unit
        override fun binary(data: ByteArray) = error("Unexpected binary")
        override fun send(message: JSONObject) { sent.add(message) }
        override suspend fun read() = JSONObject().put("type", "result").put("id", sent.size).apply {
            if (sent.size == 2 && rejection != null) {
                put("success", false).put("error", JSONObject().put("code", rejection))
            } else {
                put("success", true).put("result", JSONObject().put("features", features).apply {
                    if (sent.size == 1) put("nonce", "ab".repeat(32)) else put("install_id", installId)
                })
            }
        }
    }

    @Test fun apkProtocolNeedsSignedCurrentSubscriptionAndPermissionNegotiation() = runBlocking {
        val key = DeviceIdentity(KeyPairGenerator.getInstance("EC").apply {
            initialize(ECGenParameterSpec("secp256r1"))
        }.generateKeyPair())
        for (sub in listOf(false, true)) for (grant in listOf(false, true)) {
            val features = JSONArray().put("managed_apks")
            if (grant) features.put("device_permissions")
            val wire = OpenWire(key.id, features)
            val protocol = ViewProtocol(wire)
            assertFalse(protocol.offered("managed_apks"))
            protocol.open(key, subscribe = sub)
            assertEquals(sub && grant, protocol.offered("managed_apks"))
            assertFalse(protocol.offered("managed_app_removal"))
            assertFalse(wire.sent.any { it.has("apps") || it.has("url") })
        }
    }

    @Test fun signOutWinsOverAnInFlightRefreshAndDoesNotDependOnARendererReply() = runBlocking {
        for (destroy in listOf(true, false)) {
            val pending = kotlinx.coroutines.CompletableDeferred<Unit>()
            var visible = true
            var signedOut = 0
            val exchanges = mutableListOf<Boolean>()
            val replies = mutableListOf<JSONObject>()
            val tokens = FrontendAuth.Tokens(this, { visible }, { error("stale authentication") },
                { signedOut++ }, { error("stale problem") }) { revoke ->
                exchanges += revoke
                if (revoke) null else {
                    pending.await()
                    JSONObject().put("access_token", "stale")
                }
            }
            tokens.request(false) { replies += JSONObject(it) }
            kotlinx.coroutines.yield()
            tokens.request(false) { replies += JSONObject(it) }
            tokens.request(true) { replies += JSONObject(it); error("renderer closed") }
            tokens.request(true) { replies += JSONObject(it) }
            assertEquals(1, signedOut)
            assertEquals(listOf(false), exchanges)
            visible = !destroy
            pending.complete(Unit)
            coroutineContext[kotlinx.coroutines.Job]?.children?.toList()?.forEach { it.join() }
            assertEquals(listOf(false, true), exchanges)
            assertEquals(1, signedOut)
            assertTrue(replies.none { it.has("token") })
            if (!destroy) {
                assertEquals(4, replies.size)
                assertEquals(1, replies.count { it.getBoolean("revoke") && it.getBoolean("ok") })
            }
        }
    }

    @Test fun phoneCapabilityRequiresNegotiationAndSubscriptionEvenWithNoReadings() = runBlocking {
        val key = DeviceIdentity(KeyPairGenerator.getInstance("EC").apply {
            initialize(ECGenParameterSpec("secp256r1"))
        }.generateKeyPair())
        for (expanded in listOf(false, true)) for (subscribed in listOf(true, false)) {
            val features = JSONArray().put("device_permissions")
            if (expanded) features.put("phone_sensors_v2")
            val wire = OpenWire(key.id, features)
            val protocol = ViewProtocol(wire)
            protocol.open(key, subscribe = subscribed)
            val open = wire.sent.last()
            assertEquals(expanded && subscribed && !Product.kiosk, open.optBoolean("phone_sensors_v2"))
            assertFalse(open.has("phone_sensors"))
            assertFalse(open.has("status"))
            if (subscribed) assertEquals(expanded, PushChannel(protocol).supportsPhoneSensors)
        }
    }

    @Test fun onlyAuthorizedTabletSubscriptionsNegotiateCameraPopups() = runBlocking {
        val key = DeviceIdentity(KeyPairGenerator.getInstance("EC").apply {
            initialize(ECGenParameterSpec("secp256r1"))
        }.generateKeyPair())
        for (offered in listOf(false, true)) for (subscribed in listOf(true, false))
            for (enroll in listOf(false, true)) for (enabled in listOf(true, false)) {
                val features = JSONArray().put("device_permissions")
                if (offered) features.put("camera_popup_v1")
                val wire = OpenWire(key.id, features)
                val protocol = ViewProtocol(wire)
                protocol.open(key, subscribe = subscribed, name = if (enroll) "Test" else null, cameraPopup = enabled)
                val supported = Product.kiosk && offered && subscribed && !enroll && enabled
                assertEquals(supported, wire.sent.last().has("camera_popup_v1"))
                assertEquals(supported, wire.sent.last().optBoolean("camera_popup_v1"))
                assertEquals(supported, protocol.supportsCameraPopup)
            }
    }

    @Test fun personalStatusIsOptInPerSensorAndOnlyOnCompatibleSubscriptions() = runBlocking {
        val key = DeviceIdentity(KeyPairGenerator.getInstance("EC").apply {
            initialize(ECGenParameterSpec("secp256r1"))
        }.generateKeyPair())
        for (supported in listOf(true, false)) {
            val features = JSONArray().put("device_permissions").put("retain_battery")
            if (supported) features.put("phone_sensors_v2")
            val wire = OpenWire(key.id, features)
            val protocol = ViewProtocol(wire)
            protocol.open(key, subscribe = true)
            val push = PushChannel(protocol)
            assertEquals(supported, push.supportsPhoneSensors)
            assertFalse(wire.sent.any { it.has("phone_sensors") || it.has("retain_phone_sensors") })
            val selected = setOf("phone_power_save", "phone_wifi_signal")
            val grants = DevicePermissions(finder = true)
            val background = BackgroundPermissions(true)
            val keep = selected.takeIf { push.supportsPhoneSensors }
            val first = checkNotNull(background.fields(grants, true, 1, keep))
            assertEquals(supported, first.has("retain_phone_sensors"))
            if (supported) assertEquals(selected.sorted(), first.getJSONArray("retain_phone_sensors")
                .let { list -> (0 until list.length()).map { list.getString(it) } })
            assertTrue(first.isNull("status"))
            val withdraw = checkNotNull(background.fields(grants, false, 2, keep))
            assertEquals(setOf("permissions", "status"), withdraw.keys().asSequence().toSet())
            assertTrue(withdraw.isNull("status"))
        }
    }

    @Test fun eachBackgroundReductionUsesAFreshSubscriptionWithoutMeasuringAnything() {
        val grants = DevicePermissions(finder = true)
        val sensors = (1..8).map { "phone_sensor_$it" }.toSet()
        var window: BackgroundPermissions? = null
        for (selection in listOf(sensors, sensors.take(1).toSet(), emptySet())) {
            window?.let { previous ->
                kotlin.test.assertFailsWith<BackgroundPermissions.Resubscribe> {
                    previous.fields(grants, true, 10_001, selection)
                }
            }
            window = BackgroundPermissions(true)
            val first = checkNotNull(window.fields(grants, true, 1, selection))
            assertEquals(setOf("permissions", "status", "retain_battery", "retain_phone_sensors"),
                first.keys().asSequence().toSet())
            assertTrue(first.isNull("status"))
            assertTrue(first.getBoolean("retain_battery"))
            assertEquals(selection.size, first.getJSONArray("retain_phone_sensors").length())
            assertNull(window.fields(grants, true, 2, selection))
        }
    }

    @Test fun onlyNegotiatedBackgroundHandoffMayRetainTheLastBatteryWhileSharing() = runBlocking {
        val key = DeviceIdentity(KeyPairGenerator.getInstance("EC").apply {
            initialize(ECGenParameterSpec("secp256r1"))
        }.generateKeyPair())
        for (supported in listOf(true, false)) {
            val features = JSONArray().put("device_permissions")
            if (supported) features.put("retain_battery")
            val wire = OpenWire(key.id, features)
            val protocol = ViewProtocol(wire)
            protocol.open(key, subscribe = true)
            assertEquals(supported, protocol.supportsBatteryRetention)
            assertFalse(wire.sent.any { it.has("retain_battery") || it.has("status") })
            val grants = DevicePermissions(finder = true, reboot = true)
            val background = BackgroundPermissions(protocol.supportsBatteryRetention)
            val first = checkNotNull(background.fields(grants, true, 1))
            assertEquals(if (supported) true else null, first.opt("retain_battery"))
            assertTrue(first.has("status") && first.isNull("status"))
            assertEquals(false, first.getJSONObject("permissions").get("reboot"))
            assertEquals(true, first.getJSONObject("permissions").get("finder"))
            assertFalse(first.has("battery_level") || first.has("charging") || first.has("location"))
            assertNull(background.fields(grants, true, 2))
            val renewal = checkNotNull(background.fields(grants, true, PERMISSION_INTERVAL + 1))
            assertEquals(setOf("permissions"), renewal.keys().asSequence().toSet())
            // Even without a changed permission or a timed renewal, opting out clears the value.
            fun clear(fields: JSONObject?) {
                checkNotNull(fields)
                assertEquals(setOf("permissions", "status"), fields.keys().asSequence().toSet())
                assertTrue(fields.isNull("status"))
            }
            clear(background.fields(grants, false, PERMISSION_INTERVAL + 2))
            assertNull(background.fields(grants, true, PERMISSION_INTERVAL + 3))
            clear(BackgroundPermissions(supported).fields(grants, false, 1))
        }
    }

    @Test fun offlineOptOutCanClearOnAnExistingLocationUpdateButNeverOnOpen() = runBlocking {
        val key = DeviceIdentity(KeyPairGenerator.getInstance("EC").apply {
            initialize(ECGenParameterSpec("secp256r1"))
        }.generateKeyPair())
        for (feature in listOf(null, "device_permissions", "retain_battery")) for (reports in listOf(true, false)) {
            val features = JSONArray()
            if (feature != null) features.put(feature)
            val wire = OpenWire(key.id, features)
            val protocol = ViewProtocol(wire)
            protocol.open(key, subscribe = false)
            assertFalse(wire.sent.last().has("status"))
            protocol.reportLocation(JSONObject().put("accuracy", 15), reports)
            assertEquals(3, wire.sent.size)
            val update = wire.sent.last()
            assertTrue(update.has("location"))
            assertEquals(!reports && feature != null, update.has("status"))
            assertTrue(update.isNull("status"))
            assertFalse(update.has("permissions") || update.has("retain_battery") || update.has("battery_level"))
        }
    }

    @Test fun registeredReconnectOnlyAddsTheRunningVersionWhenAdvertised() = runBlocking {
        val key = DeviceIdentity(KeyPairGenerator.getInstance("EC").apply {
            initialize(ECGenParameterSpec("secp256r1"))
        }.generateKeyPair())
        store.save(Configuration(site, DisplayMode(Product.kiosk), "credential", installId = key.id))
        val home = checkNotNull(store.read())
        assertTrue(home.registered && !home.reports && !home.shareLocation)
        assertTrue(home.wantsDelivery(true, false, false, false))
        assertFalse(home.wantsDelivery(false, true, false, false))

        // The same installed identity may reconnect to a server that upgraded or rolled back.
        for (version in listOf(true, false)) for (supported in listOf(false, true)) for (subscribe in listOf(false, true)) {
            val features = JSONArray().put("kiosk_protection").put("unknown_feature")
            if (supported) features.put("device_permissions")
            if (version) features.put("installed_app_version")
            val wire = OpenWire(key.id, features)
            val protocol = ViewProtocol(wire)
            protocol.open(key, subscribe) {
                assertTrue(supported && subscribe)
                com.smartqasa.view.mobile.DevicePermissions(finder = true)
            }
            assertEquals(supported && subscribe, protocol.supportsPermissions)
            assertEquals(subscribe, protocol.supportsProtection)
            assertEquals(listOf("challenge", "open").map { VIEW_API + it }, wire.sent.map { it.getString("type") })
            assertEquals(setOf("id", "type"), wire.sent.first().keys().asSequence().toSet())
            val open = wire.sent.last()
            val expected = mutableSetOf("id", "type", "public_key", "signature", "enroll", "subscribe")
            if (version) expected.add("app_version")
            if (supported && subscribe) expected.add("permissions")
            assertEquals(expected.toSet(), open.keys().asSequence().toSet())
            assertFalse(open.getBoolean("enroll"))
            assertEquals(subscribe, open.getBoolean("subscribe"))
            if (version) assertEquals(BuildConfig.VERSION_NAME, open.get("app_version"))
            if (supported && subscribe) {
                val grants = open.getJSONObject("permissions")
                assertEquals(2, grants.length())
                assertEquals(true, grants.get("finder"))
                assertEquals(false, grants.get("reboot"))
            }
        }
        assertFalse(checkNotNull(store.read()).reports)
    }

    @Test fun versionRefreshNeverEnrollsOrSubscribesOnRejectedOpens() = runBlocking {
        val key = DeviceIdentity(KeyPairGenerator.getInstance("EC").apply {
            initialize(ECGenParameterSpec("secp256r1"))
        }.generateKeyPair())
        val features = JSONArray().put("installed_app_version")
        for (wire in listOf(OpenWire(key.id, features, "revoked"), OpenWire("different", features))) {
            val protocol = ViewProtocol(wire)
            val failure = assertFailsWith<ViewFailure> { protocol.open(key, subscribe = true) }
            assertEquals(if (wire.rejection == null) ViewError.AUTHORIZATION else ViewError.REVOKED, failure.reason)
            assertEquals(0, protocol.subscription)
            assertEquals(2, wire.sent.size)
            assertFalse(wire.sent.last().getBoolean("enroll"))
        }
    }

    @Test fun errorRepliesCannotBecomeRegistrations() {
        for ((code, reason) in mapOf("unknown_command" to ViewError.MISSING, "not_authorized" to ViewError.AUTHORIZATION,
            "revoked" to ViewError.REVOKED, "not_registered" to ViewError.REVOKED, "unavailable" to ViewError.UNAVAILABLE)) {
            val packet = JSONObject().put("type", "result").put("id", 1).put("success", false)
                .put("error", JSONObject().put("code", code))
            assertEquals(reason, assertFailsWith<ViewFailure> { packet.viewResult(1) }.reason)
            assertEquals(ViewError.INVALID, assertFailsWith<ViewFailure> { packet.viewResult(2) }.reason)
        }
    }

    @Test fun flatStatusContainsOnlyAvailablePermittedReadingsAndNoIdentity() {
        for (kiosk in listOf(false, true)) for (permission in listOf(false, true)) {
            val batch = Status(null, null, true, kiosk, maintenance = permission).fields()
            if (kiosk) assertEquals(permission, batch.getBoolean("view_remote_maintenance"))
            else assertFalse(batch.has("view_remote_maintenance") || batch.has("dashboard_capture"))
            assertEquals(if (kiosk) "Kiosk" else "Phone", batch.getString("display_mode"))
            java.time.Instant.parse(batch.getString("last_check_in"))
            assertEquals(if (kiosk) 5 else 3, batch.length())
            assertFalse(batch.has("install_id") || batch.has("battery_level"))
        }
    }

    @Test fun onlyExplicitFreshCommandsCanPassThePersistentGate() {
        val prefs = app.getSharedPreferences("gate-test", 0)
        val gate = Gate(prefs)
        fun event(action: String, id: String, issued: Long) = JSONObject().put("kind", "command").put("message", "view_maintenance")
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

    @Test fun portalClockAcceptsOnlyLocalBuiltInSoundsWithABoundedTokenAndGain() {
        fun parse(command: String, payload: String) = FrontendAuth.request(
            """{"type":"externalBus","payload":{"id":4,"type":"smartqasa/clock/$command","payload":$payload}}""")
            as Request.Clock
        val play = parse("play", """{"token":"timer-3","kind":"timer","volume":61}""")
        assertEquals(PortalClock.Play("timer-3", "timer", 61), play.action)
        assertEquals(PortalClock.Stop("timer-3"), parse("stop", """{"token":"timer-3"}""").action)
        val accepted = JSONObject(play.reply(true)).getJSONObject("bus")
        assertEquals(4, accepted.getInt("id"))
        assertTrue(accepted.getBoolean("success"))
        assertTrue(accepted.getBoolean("result"))
        assertNull(parse("stop", """{"token":"timer-3","kind":"alarm"}""").action)
        for (bad in listOf("", "a".repeat(65), "a_b", "a/b", "a b"))
            assertNull(parse("stop", """{"token":"$bad"}""").action)
        for (invalid in listOf("""{"token":"x","kind":"alarm","volume":-1}""",
            """{"token":"x","kind":"alarm","volume":101}""", """{"token":"x","kind":"alarm","volume":0.9}""",
            """{"token":"x","kind":"timer","volume":"10"}""", """{"token":"x","kind":"finder","volume":55}""",
            """{"token":"x","kind":"alarm","volume":60,"url":"https://invalid.example"}""")) {
            val request = parse("play", invalid)
            assertNull(request.action)
            val declined = JSONObject(request.reply(false)).getJSONObject("bus")
            assertEquals(4, declined.getInt("id"))
            assertFalse(declined.getBoolean("success"))
            assertFalse(declined.has("result"))
        }
    }

    @Test fun portalVolumeRejectsUnknownChannelsMalformedValuesAndExtraArguments() {
        fun parse(type: String, args: String = "") = FrontendAuth.request(
            """{"type":"externalBus","payload":{"id":25,"type":"smartqasa/volume/$type"$args}}""") as Request.Volume
        fun set(payload: String) = parse("set", ""","payload":$payload""")
        assertEquals(PortalVolume.Read, parse("get").action)
        assertNull(parse("get", ""","payload":{}""").action)
        assertEquals(PortalVolume.SetLevel(Sound.MEDIA, 0), set("""{"channel":"media","value":0}""").action)
        assertEquals(PortalVolume.SetLevel(Sound.ALARM, 100), set("""{"channel":"alarm","value":100}""").action)
        assertEquals(PortalVolume.SetLevel(Sound.SYSTEM, 60), set("""{"channel":"system","value":60}""").action)
        assertEquals(PortalVolume.SetMute(Sound.NOTIFICATION, false),
            set("""{"channel":"notification","muted":false}""").action)
        for (invalid in listOf("""{"channel":"media","value":-1}""", """{"channel":"alarm","value":101}""",
            """{"channel":"ring","muted":true}""", """{"channel":"media","value":"50"}""",
            """{"channel":"media","value":50.5}""", """{"channel":"media","muted":1}""",
            """{"channel":"media","muted":true,"value":1}""", """{"channel":"media","value":1,"steps":true}""",
            """{"channel":"media"}""", "null", "[]")) {
            val request = set(invalid)
            assertNull(request.action)
            val reply = JSONObject(request.reply(null)).getJSONObject("bus")
            assertEquals(25, reply.getInt("id"))
            assertEquals("result", reply.getString("type"))
            assertFalse(reply.getBoolean("success"))
            assertTrue(reply.has("error"))
            assertFalse(reply.has("result"))
        }
        val data = JSONObject().put("channels", JSONArray())
        val ok = JSONObject(parse("get").reply(data)).getJSONObject("bus")
        assertTrue(ok.getBoolean("success"))
        assertEquals(25, ok.getInt("id"))
        assertEquals(data.toString(), ok.getJSONObject("result").toString())
    }

    @Test fun settingsIsAnArgumentFreeLocalRequest() {
        fun parse(extra: String) = FrontendAuth.request(
            """{"type":"externalBus","payload":{"id":1,"type":"config_screen/show"$extra}}""")
        assertEquals(Request.Settings, parse(""))
        for (extra in listOf(""","target":"security"""", ""","payload":{}""", ""","pin":1"""))
            assertNull(parse(extra))
    }

    @Test fun frontendCanNegotiateCapabilitiesBeforeAskingForAToken() {
        for (id in listOf(1, 42)) {
            val request = FrontendAuth.request("""{"type":"externalBus","payload":{"type":"config/get","id":$id}}""")
            check(request is Request.Capabilities)
            val routeApproved = id == 42
            val response = JSONObject(request.reply(routeApproved))
            assertEquals(1, response.length())
            val message = response.getJSONObject("bus")
            assertEquals(id, message.getInt("id"))
            assertEquals("result", message.getString("type"))
            assertTrue(message.getBoolean("success"))
            val capabilities = message.getJSONObject("result")
            assertTrue(capabilities.getBoolean("smartqasaView"))
            assertEquals(Product.kiosk, capabilities.getBoolean("smartqasaViewKiosk"))
            assertEquals(Product.kiosk, capabilities.has("smartqasaPortalMotion"))
            assertEquals(Product.kiosk, capabilities.optBoolean("smartqasaPortalMotion"))
            assertEquals(Product.kiosk, capabilities.has("smartqasaPortalBrightness"))
            assertEquals(Product.kiosk && routeApproved, capabilities.optBoolean("smartqasaPortalBrightness"))
            assertEquals(Product.kiosk && routeApproved, capabilities.has("smartqasaPortalVolume"))
            assertEquals(Product.kiosk && routeApproved, capabilities.optBoolean("smartqasaPortalVolume"))
            assertEquals(Product.kiosk && routeApproved, capabilities.has("smartqasaPortalClock"))
            assertEquals(Product.kiosk && routeApproved, capabilities.optBoolean("smartqasaPortalClock"))
            for (key in listOf("smartqasaViewCamera", "smartqasaViewCameraTalk")) {
                assertEquals(Product.kiosk && routeApproved, capabilities.has(key))
                assertEquals(Product.kiosk && routeApproved, capabilities.optBoolean(key))
            }
            assertTrue(capabilities.getBoolean("hasSettingsScreen"))
            assertTrue(capabilities.getBoolean("smartqasaAppLaunch"))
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
