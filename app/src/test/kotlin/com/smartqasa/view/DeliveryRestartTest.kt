package com.smartqasa.view

import android.content.Context
import android.os.Looper
import com.smartqasa.view.connection.DeviceIdentity
import com.smartqasa.view.connection.HomeRoutes
import com.smartqasa.view.connection.VIEW_API
import com.smartqasa.view.connection.Vault
import com.smartqasa.view.connection.ViewError
import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.core.DisplayMode
import com.smartqasa.view.mobile.DashboardCapture
import com.smartqasa.view.mobile.Delivery
import com.smartqasa.view.mobile.ViewClient
import java.security.KeyPairGenerator
import java.security.spec.ECGenParameterSpec
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31], shadows = [NotificationNavigationTest.TestVault::class, DeliveryRestartTest.TestIdentity::class])
class DeliveryRestartTest {
    // Substitute only the Android Keystore. The worker must reopen the same registered key.
    @Implements(DeviceIdentity.Companion::class, isInAndroidSdk = false)
    internal class TestIdentity {
        @Implementation fun load(context: Context, home: String, expected: String?): DeviceIdentity {
            check(SettingsStore(context).read()?.dashboard?.origin == home && expected == key.id)
            return key
        }

        companion object {
            val key = DeviceIdentity(KeyPairGenerator.getInstance("EC").apply {
                initialize(ECGenParameterSpec("secp256r1"))
            }.generateKeyPair())
        }
    }

    @Test fun pushRecoversAfterHaStartsBeforeViewWithoutAnotherAttach() {
        val screen = Robolectric.buildActivity(MainActivity::class.java).get()
        val routes = HomeRoutes(screen, screen.lifecycle) { "wifi:Home" }
        val client = ViewClient(screen, routes, { _, _ -> error("No commands expected") }, { false },
            DashboardCapture(screen) { null }, { error("No protection changes expected") }, { 50 }, { "Dashboard" })
        val main = shadowOf(Looper.getMainLooper())
        val store = SettingsStore(screen)
        val id = TestIdentity.key.id
        val sockets = CopyOnWriteArrayList<WebSocket>()
        val opens = CopyOnWriteArrayList<JSONObject>()
        val reports = AtomicInteger()
        MockWebServer().use { server ->
            server.start()
            val site = assertNotNull(Dashboard.forSetup("http://127.0.0.1:" + server.port))
            store.save(Configuration(site, DisplayMode(kiosk = Product.kiosk),
                Vault.seal("fixture", site.origin, null), "wifi:Home", installId = id, localAccess = true, reports = false))
            val home = assertNotNull(store.read())
            assertTrue(home.deliveryEnabled)
            assertNotNull(routes.activeNetwork)
            repeat(3) { attempt ->
                server.enqueue(MockResponse.Builder().body("""{"access_token":"fixture","expires_in":1800}""").build())
                server.enqueue(MockResponse.Builder().webSocketUpgrade(object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        sockets.add(webSocket)
                        webSocket.send("""{"type":"auth_required"}""")
                    }

                    override fun onMessage(webSocket: WebSocket, text: String) {
                        val request = JSONObject(text)
                        val reply = JSONObject().put("id", request.optInt("id")).put("type", "result")
                        fun reject(code: String) = reply.put("success", false).put("error", JSONObject().put("code", code))
                        fun accept(result: JSONObject) = reply.put("success", true).put("result", result)
                        val response = when (request.getString("type")) {
                            "auth" -> JSONObject().put("type", "auth_ok")
                            VIEW_API + "challenge" -> if (attempt == 1) reject("unknown_command")
                                else accept(JSONObject().put("nonce", "a".repeat(64)))
                            VIEW_API + "open" -> {
                                opens.add(request)
                                accept(JSONObject().put("install_id", id))
                            }
                            VIEW_API + "report" -> if (reports.incrementAndGet() == 2) reject("invalid_report")
                                else accept(JSONObject())
                            else -> reject("unknown_command")
                        }
                        webSocket.send(response.toString())
                    }
                }).build())
            }
            // OkHttp and signing use real IO threads. Only advance the main clock for retry delays.
            fun await(step: String, ready: () -> Boolean) {
                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8)
                while (!ready()) {
                    main.idle()
                    check(System.nanoTime() < deadline) {
                        "$step timed out, requests=${server.requestCount}, opens=${opens.size}, reports=$reports"
                    }
                    Thread.sleep(5)
                }
            }
            try {
                Delivery.attach(client)
                await("initial subscription") { Delivery.connected && reports.get() == 1 }
                assertTrue(sockets.first().close(1001, "HA restart"))
                await("disconnect") { !Delivery.connected }
                main.idleFor(2_001, TimeUnit.MILLISECONDS)
                await("HA starting") { store.issue(id) == ViewError.MISSING.name }
                assertEquals(1, opens.size)
                main.idleFor(4_001, TimeUnit.MILLISECONDS)
                await("automatic resubscribe") { Delivery.connected && Delivery.statusRejected(home) }
                assertNull(store.issue(id))
                assertEquals(id, store.read()?.installId)
                assertEquals(2, opens.size)
                assertTrue(opens.all { it.getBoolean("subscribe") && !it.getBoolean("enroll") })
                assertEquals(opens.first().getString("public_key"), opens.last().getString("public_key"))
                main.idleFor(10_001, TimeUnit.MILLISECONDS)
                await("status recovery on same socket") { reports.get() == 3 && !Delivery.statusRejected(home) }
                assertTrue(Delivery.connected)
                assertTrue(sockets.last().close(1001, "HA restart"))
                await("second disconnect") { !Delivery.connected }
            } finally {
                Delivery.detach(client)
                main.idleFor(65_000, TimeUnit.MILLISECONDS)
            }
            assertEquals(6, server.requestCount)
        }
    }
}
