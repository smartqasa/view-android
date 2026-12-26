package com.smartqasa.view

import android.Manifest
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.view.WindowManager
import com.smartqasa.view.connection.ChannelIO
import com.smartqasa.view.connection.DeviceIdentity
import com.smartqasa.view.connection.Session
import com.smartqasa.view.connection.ViewProtocol
import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.core.DisplayMode
import com.smartqasa.view.core.HomeNetwork
import com.smartqasa.view.mobile.Delivery
import com.smartqasa.view.mobile.Destination
import com.smartqasa.view.mobile.DevicePermissions
import com.smartqasa.view.mobile.Gate
import com.smartqasa.view.mobile.PushChannel
import com.smartqasa.view.mobile.Status
import com.smartqasa.view.mobile.ViewClient
import com.smartqasa.view.mobile.destination
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetworkCapabilities
import org.robolectric.util.ReflectionHelpers
import java.security.KeyPairGenerator
import java.security.spec.ECGenParameterSpec
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31, 37])
class RemoteBrightnessTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val store get() = SettingsStore(app)
    private val site = checkNotNull(Dashboard.forSetup("http://192.168.1.8:8123/smartqasa-portal"))
    private fun home(id: String) = Configuration(site, DisplayMode(kiosk = true), "session",
        HomeNetwork.ETHERNET, installId = id, reports = true, remoteDisplay = true, localAccess = true)

    // ViewNumber → payload("brightness", value) → Channel.send on the subscribed HA socket.
    private fun event(id: Int, value: Int, issued: Long) = JSONObject("""
        {"message":"view_maintenance","kind":"command","hass_confirm_id":"${id.toString(16).padStart(32, 'f')}",
         "data":{"command":"brightness","value":$value,"issued_at":$issued,
                 "request_id":"${id.toString(16).padStart(32, '0')}"}}
    """)

    @Test fun freshSliderValuesInTheSameSecondSurviveWhileReplayAndStaleInputStayBlocked() {
        val prefs = app.getSharedPreferences("maintenance", 0)
        val gate = Gate(prefs)
        val saved = home("test")
        val now = 1_800_000_000L
        val first = event(1, 12, now)
        assertNull(gate.accept(first, now, saved.copy(remoteDisplay = false)))
        assertNull(gate.accept(first, now, saved.copy(display = DisplayMode())))
        if (!Product.kiosk) {
            assertNull(gate.accept(first, now, saved))
            return
        }
        assertEquals(12, gate.accept(first, now, saved)?.value)
        assertEquals(75, gate.accept(event(2, 75, now), now, saved)?.value)
        assertEquals(0, gate.accept(event(3, 0, now + 1), now + 1, saved)?.value)
        assertNull(Gate(prefs).accept(first, now + 3, saved))
        assertNull(gate.accept(event(4, 70, now - 61), now, saved))
        assertNull(gate.accept(event(5, 70, now + 11), now, saved))
        assertNull(gate.accept(event(6, 101, now), now, saved))
    }

    @Test fun confirmedLanSliderUpdatesTheActualViewWindowSavedLevelAndNextReport() {
        assumeTrue(Product.kiosk)
        if (Build.VERSION.SDK_INT >= 37) shadowOf(app).grantPermissions(Manifest.permission.ACCESS_LOCAL_NETWORK)
        // Robolectric 31 does not auto-grant the merged AndroidX signature permission.
        if (Build.VERSION.SDK_INT < 33)
            shadowOf(app).grantPermissions(app.packageName + ".DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
        val manager = app.getSystemService(ConnectivityManager::class.java)
        val caps = ShadowNetworkCapabilities.newInstance()
        shadowOf(caps).addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
        shadowOf(manager).setNetworkCapabilities(checkNotNull(manager.activeNetwork), caps)
        val key = DeviceIdentity(KeyPairGenerator.getInstance("EC").apply {
            initialize(ECGenParameterSpec("secp256r1"))
        }.generateKeyPair())
        val saved = home(key.id)
        val firstReport = CompletableDeferred<JSONObject>()
        val wire = object : ChannelIO {
            val received = ArrayDeque<JSONObject>()
            override suspend fun read() = received.removeFirst()
            override fun send(message: JSONObject) {
                val result = when (message.getString("type")) {
                    "smartqasa_view/v1/challenge" -> JSONObject().put("nonce", "a".repeat(64))
                    "smartqasa_view/v1/open" -> JSONObject().put("install_id", key.id)
                    "smartqasa_view/v1/confirm" -> null
                    "smartqasa_view/v1/report" -> {
                        firstReport.complete(message.getJSONObject("status"))
                        return
                    }
                    else -> error("Unexpected request")
                }
                result?.put("features", org.json.JSONArray().put("device_permissions"))
                received.add(JSONObject().put("type", "result").put("id", message.getInt("id"))
                    .put("success", true).put("result", result ?: JSONObject.NULL))
            }
            override fun binary(data: ByteArray) = error("Unexpected binary frame")
            override fun close() = Unit
        }
        // Start without a subscription, then inject only the in-memory registered session.
        store.save(saved.copy(credential = null, installId = null))
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup().windowFocusChanged(true)
        val activity = controller.get()
        try {
            store.save(saved)
            ReflectionHelpers.setField(activity, "config", saved)
            val client = ReflectionHelpers.callInstanceMethod<ViewClient>(activity, "getClient")
            ReflectionHelpers.setStaticField(Delivery::class.java, "connected", true)
            val session = Session.forDelivery(client.routes, saved, site) {}
            runBlocking {
                val protocol = ViewProtocol(wire)
                protocol.open(key, subscribe = true)
                val push = PushChannel(protocol)
                assertTrue(push.supportsPermissions)
                for ((index, value) in listOf(13, 86, 0).withIndex()) {
                    wire.received.add(JSONObject().put("id", protocol.subscription).put("type", "event")
                        .put("event", event(index + 1, value, Instant.now().epochSecond)))
                    val command = push.nextConfirmed()
                    val live = assertNotNull(store.read())
                    assertEquals(Destination.CONTROL, live.destination(command, true, false, false))
                    client.handle(command, live, session, push.supportsPermissions)
                    val updated = assertNotNull(store.read())
                    assertEquals(value, updated.display.brightness)
                    assertEquals(if (value == 0) WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                        else value / 100f, activity.window.attributes.screenBrightness)
                    assertEquals(value, Status.read(app, updated, "Dashboard").fields().getInt("brightness"))
                }
                // Simulate an IO sample which began at 86 before the final switch to Android's level.
                var stale = true
                val reporting = launch {
                    client.report(session, push, current = {
                        if (stale) {
                            stale = false
                            saved.copy(display = saved.display.copy(brightness = 86))
                        } else assertNotNull(store.read())
                    }, permissions = { DevicePermissions() })
                }
                try {
                    assertEquals(0, withTimeout(5_000) { firstReport.await() }.getInt("brightness"))
                } finally {
                    reporting.cancelAndJoin()
                }
            }
        } finally {
            ReflectionHelpers.setStaticField(Delivery::class.java, "connected", false)
            controller.pause().stop().destroy()
        }
    }
}
