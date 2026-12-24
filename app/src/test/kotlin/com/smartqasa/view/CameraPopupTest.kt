package com.smartqasa.view

import android.Manifest
import android.os.Looper
import android.webkit.ValueCallback
import android.webkit.WebView
import com.smartqasa.view.browser.CameraTalk
import com.smartqasa.view.browser.DashboardSurface
import com.smartqasa.view.connection.ChannelIO
import com.smartqasa.view.connection.DeviceIdentity
import com.smartqasa.view.connection.FrontendAuth
import com.smartqasa.view.connection.HomeRoutes
import com.smartqasa.view.connection.Session
import com.smartqasa.view.connection.ViewProtocol
import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.core.DisplayMode
import com.smartqasa.view.core.HomeNetwork
import com.smartqasa.view.mobile.CameraPopup
import com.smartqasa.view.mobile.DashboardCapture
import com.smartqasa.view.mobile.Delivery
import com.smartqasa.view.mobile.PushChannel
import com.smartqasa.view.mobile.ViewClient
import java.security.KeyPairGenerator
import java.security.spec.ECGenParameterSpec
import java.time.Instant
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37])
class CameraPopupTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val site = checkNotNull(Dashboard.forSetup("https://home.example.org/smartqasa-dash"))
    private val saved = Configuration(site, DisplayMode(true), "session", installId = "test",
        reports = true, remoteDisplay = true)
    private val camera = "camera.front_doorbell"
    private val now get() = Instant.now().epochSecond
    private fun advance(ms: Long = 10) = shadowOf(Looper.getMainLooper()).idleFor(ms, TimeUnit.MILLISECONDS)
    private fun event(id: Char = 'a', receipt: Char = 'b', time: Long = now,
        modify: JSONObject.() -> Unit = {}) = JSONObject().put("kind", "command").put("message", "view_camera")
        .put("hass_confirm_id", receipt.toString().repeat(32)).put("data", JSONObject()
            .put("camera", camera).put("duration", 30).put("wake", true).put("fullscreen", false)
            .put("issued_at", time).put("request_id", id.toString().repeat(32)).apply(modify))

    @Test fun fixedShapeOnlyNoUrlsActionsOrExtraKeys() {
        for (duration in listOf(5, 300)) {
            val detail = assertNotNull(CameraPopup.parse(event {
                put("duration", duration).put("lock", "lock.front_door_lock")
            })).detail()
            assertEquals(setOf("camera", "duration", "wake", "fullscreen", "request_id", "lock"),
                detail.keys().asSequence().toSet())
            assertEquals("lock.front_door_lock", detail["lock"])
        }
        assertFalse(assertNotNull(CameraPopup.parse(event())).detail().has("lock"))
        for ((key, value) in listOf("camera" to "https://example.org", "camera" to "camera.x.y",
            "camera" to "camera._front", "camera" to "camera.test?stream", "camera" to "camera." + "a".repeat(250),
            "camera" to "button.door", "duration" to 4, "duration" to 301, "duration" to 30.0,
            "duration" to "30", "wake" to 1, "fullscreen" to "false", "issued_at" to now.toDouble(),
            "lock" to "script.unlock", "lock" to JSONObject.NULL, "lock" to "lock.front/door",
            "lock" to "lock.test'", "service" to "lock.unlock", "audio" to true, "request_id" to "A".repeat(32)))
            assertNull(CameraPopup.parse(event { put(key, value) }), key)
        for (field in event().getJSONObject("data").keys().asSequence())
            assertNull(CameraPopup.parse(event { remove(field) }))
        assertNull(CameraPopup.parse(event().put("kind", "notification")))
        assertNull(CameraPopup.parse(event().put("message", "view_maintenance")))
        assertNull(CameraPopup.parse(event(receipt = 'x')))
    }

    @Test fun shortReplayWindowPersistsAcrossReconnectAndRechecksExpiry() {
        val time = 1_800_000_000L
        val prefs = app.getSharedPreferences("popup", 0)
        assertNull(CameraPopup.parse(event(time = time - 31), time))
        assertNull(CameraPopup.parse(event(time = time + 3), time))
        val valid = assertNotNull(CameraPopup.parse(event(time = time), time))
        assertTrue(valid.consume(prefs, time))
        assertFalse(valid.consume(prefs, time + 1))
        assertFalse(assertNotNull(CameraPopup.parse(event('c', 'b', time), time)).consume(prefs, time))
        assertFalse(assertNotNull(CameraPopup.parse(event('a', 'd', time), time)).consume(prefs, time))
        assertFalse(assertNotNull(CameraPopup.parse(event('c', 'd', time), time)).consume(prefs, time + 31))
        assertFalse(camera in prefs.all.toString())
    }

    @Test fun requiresForegroundTabletDisplayGrantStatusAndApprovedLan() {
        assertEquals(Product.kiosk, CameraPopup.allowed(saved))
        for (other in listOf(saved.copy(remoteDisplay = false), saved.copy(reports = false),
            saved.copy(installId = null), saved.copy(credential = null), saved.copy(display = DisplayMode(false))))
            assertFalse(CameraPopup.allowed(other))
        val local = Configuration(checkNotNull(Dashboard.forSetup("http://192.168.1.5:8123")),
            DisplayMode(true), "session", HomeNetwork.ETHERNET, installId = "fixture", remoteDisplay = true,
            reports = true, localAccess = true)
        assertEquals(Product.kiosk, CameraPopup.allowed(local))
        assertFalse(CameraPopup.allowed(local.copy(localAccess = false)))
    }

    @Test fun onlyCurrentConfirmedEventReachesTheRegisteredPortalOnce() {
        if (!Product.kiosk) return
        val key = DeviceIdentity(KeyPairGenerator.getInstance("EC").apply {
            initialize(ECGenParameterSpec("secp256r1"))
        }.generateKeyPair())
        val wire = object : ChannelIO {
            val frames = ArrayDeque<JSONObject>()
            val receipts = mutableListOf<String>()
            override fun close() = Unit
            override fun binary(data: ByteArray) = error("No binary requests")
            override suspend fun read() = frames.removeFirst()
            override fun send(message: JSONObject) {
                val id = message.getInt("id")
                val result = JSONObject()
                when (id) {
                    1, 2 -> result.put("nonce", "1".repeat(64)).put("install_id", key.id)
                        .put("features", JSONArray().put("device_permissions").put("camera_popup_v1"))
                    else -> {
                        assertEquals("smartqasa_view/v1/confirm", message.getString("type"))
                        receipts += message.getString("confirm_id")
                    }
                }
                frames.add(JSONObject().put("type", "result").put("id", id).put("success", id != 3).put("result", result))
            }
        }
        val activity = Robolectric.buildActivity(MainActivity::class.java).get()
        var allowed = true
        var opened = false
        var rings = 0
        var address = site.url
        val scripts = mutableListOf<String>()
        val page = object : WebView(app) {
            override fun getUrl() = address
            override fun evaluateJavascript(script: String, callback: ValueCallback<String>?) {
                if (script == DashboardSurface.STATUS) callback?.onReceiveValue("\"active\"")
                else { scripts += script; callback?.onReceiveValue(if (opened) "\"opened\"" else "true") }
            }
        }
        val surface = DashboardSurface(page, CoroutineScope(Dispatchers.Main.immediate), site,
            { true }, {}, {}, dashboardAllowed = { allowed }, cameraChime = { rings++ })
        val client = ViewClient(activity, HomeRoutes(activity, activity.lifecycle), { _, _ -> error("Unexpected action") },
            { false }, DashboardCapture(activity) { null }, { error("No lock") }, { 50 }, { "Screensaver" }, { surface })
        val home = Configuration(site, DisplayMode(true), "session", installId = key.id,
            reports = true, remoteDisplay = true)
        val store = SettingsStore(activity)
        store.save(home)
        val session = Session.guarded(home, site) {}
        ReflectionHelpers.setStaticField(Delivery::class.java, "connected", true)
        try {
            surface.refresh()
            advance()
            val request = assertNotNull(CameraPopup.parse(event()))
            assertFalse(surface.cameraReady(assertNotNull(CameraPopup.parse(event { put("wake", false) }))))
            address = site.url + "-other"
            assertFalse(surface.cameraReady(request))
            address = site.url
            allowed = false
            assertFalse(client.cameraReady(request, home))
            allowed = true
            assertTrue(client.cameraReady(request, home))
            runBlocking {
                val protocol = ViewProtocol(wire)
                protocol.open(key, true, cameraPopup = true)
                val push = PushChannel(protocol, cameraReady = { client.cameraReady(it, home) })
                fun deliver(message: JSONObject) {
                    wire.frames.add(JSONObject().put("id", 2).put("type", "event").put("event", message))
                }
                deliver(event('c', 'd') { put("url", "http://other") })
                deliver(event('1', '2'))
                deliver(event('3', '2'))
                deliver(event())
                val confirmed = push.nextConfirmed()
                assertEquals(listOf("2".repeat(32), "b".repeat(32)), wire.receipts)
                assertEquals("b".repeat(32), confirmed["hass_confirm_id"])
                opened = true
                client.camera(confirmed, home, session)
                client.camera(confirmed, home, session)
                assertEquals(1, rings)
                opened = false
                client.camera(event('6', '7'), home, session)
                assertEquals(1, rings)
                store.save(home.copy(reports = false))
                opened = true
                client.camera(event('4', '5'), home, session)
                assertEquals(2, scripts.size)
                assertTrue(scripts.all { "__viewPortalCameraPopup" in it })
                assertEquals(1, rings)
            }
        } finally {
            ReflectionHelpers.setStaticField(Delivery::class.java, "connected", false)
            surface.stop()
        }
    }

    @Test fun talkRequiresTrustedGestureAndExactRequestAndEndsOnLoss() {
        val raw = JSONObject().put("id", "a".repeat(32)).put("camera", camera)
            .put("token", "e".repeat(32)).put("action", "start")
        val packet = JSONObject().put("type", "portalCameraTalk").put("payload", raw)
        assertEquals(Product.kiosk, FrontendAuth.request(packet.toString()) is FrontendAuth.Request.Camera)
        assertNull(FrontendAuth.request(packet.put("extra", true).toString()))
        assertNull(CameraTalk.parse(JSONObject(raw.toString()).put("source", "url")))
        if (!Product.kiosk) return
        val command = assertNotNull(CameraTalk.parse(raw))
        val controller = Robolectric.buildActivity(MainActivity::class.java)
        var running = false
        val talk = CameraTalk(controller.get()) { send ->
            running = true
            try { send("AAAA"); awaitCancellation() } finally { running = false }
        }
        var proof = false
        var current = true
        val page = object : WebView(app) {
            override fun getUrl() = site.url
            override fun evaluateJavascript(script: String, callback: ValueCallback<String>?) {
                assertTrue("__viewPortalCameraCheck" in script)
                callback?.onReceiveValue(proof.toString())
            }
        }
        val received = mutableListOf<JSONObject>()
        fun send(value: CameraTalk.Command = command) {
            talk.request(value, page, site, { current }, { received += it })
            advance()
        }
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        send()
        talk.displayed(assertNotNull(CameraPopup.parse(event())))
        send()
        proof = true
        send(command.copy(id = "f".repeat(32)))
        send(command.copy(camera = "camera.other"))
        assertFalse(running)
        assertTrue(received.none { it.has("pcm") })
        send()
        assertTrue(running)
        assertEquals("AAAA", received.last()["pcm"])
        talk.displayed(assertNotNull(CameraPopup.parse(event('4', '5'))))
        assertTrue(running)
        send(command.copy(start = false))
        assertFalse(running)
        send()
        assertFalse(running)
        send(command.copy(id = "4".repeat(32)))
        assertTrue(running)
        current = false
        advance(320)
        assertFalse(running)
        current = true
        send(command.copy(id = "4".repeat(32)))
        assertTrue(running)
        talk.pause()
        advance()
        assertFalse(running)
        talk.close()
    }
}
