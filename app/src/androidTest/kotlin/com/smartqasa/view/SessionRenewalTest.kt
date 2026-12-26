package com.smartqasa.view

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.test.platform.app.InstrumentationRegistry
import com.smartqasa.view.connection.DeviceIdentity
import com.smartqasa.view.connection.Session
import com.smartqasa.view.connection.VIEW_API
import com.smartqasa.view.connection.Vault
import com.smartqasa.view.connection.ViewError
import com.smartqasa.view.connection.ViewFailure
import com.smartqasa.view.connection.openCredential
import com.smartqasa.view.connection.verifySignIn
import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.core.DisplayMode
import com.smartqasa.view.mobile.AlertOptions
import java.net.InetAddress
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Only a loopback test server and disposable, independently named preference files. */
class SessionRenewalTest {
    private class Fixture : ContextWrapper(InstrumentationRegistry.getInstrumentation().targetContext), AutoCloseable {
        private val prefix = "renewal-${UUID.randomUUID()}-"
        private val files = mutableSetOf<String>()
        override fun getApplicationContext(): Context = this
        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
            files.add(prefix + name)
            return super.getSharedPreferences(prefix + name, mode)
        }
        override fun close() { files.forEach { baseContext.deleteSharedPreferences(it) } }
    }

    private class Home(private val id: String) : WebSocketListener() {
        private val nonce = UUID.randomUUID().toString().replace("-", "").repeat(2)
        private val received = CopyOnWriteArrayList<JSONObject>()

        override fun onOpen(webSocket: WebSocket, response: Response) {
            webSocket.send("""{"type":"auth_required"}""")
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            val request = JSONObject(text)
            received.add(request)
            val result = JSONObject().put("type", "result").put("id", request.optInt("id")).put("success", true)
            val response = when (request.getString("type")) {
                "auth" -> JSONObject().put("type", "auth_ok")
                VIEW_API + "challenge" -> result.put("result", JSONObject().put("nonce", nonce))
                VIEW_API + "open" -> if (received.first().optString("access_token") == "right-account")
                    result.put("result", JSONObject().put("install_id", id))
                else result.put("success", false).put("error", JSONObject().put("code", "not_authorized"))
                else -> return webSocket.cancel()
            }
            webSocket.send(response.toString())
        }

        fun assertProof(token: String, identity: DeviceIdentity) {
            assertEquals(listOf("auth", VIEW_API + "challenge", VIEW_API + "open"), received.map { it.getString("type") })
            assertEquals(token, received.first().getString("access_token"))
            val open = received.last()
            assertFalse(open.getBoolean("enroll"))
            assertFalse(open.getBoolean("subscribe"))
            assertFalse(open.has("name") || open.has("permissions") || open.has("status"))
            assertEquals(identity.proof(nonce, false).getString("public_key"), open.getString("public_key"))
            val publicKey = Base64.getDecoder().decode(open.getString("public_key"))
            assertTrue(Signature.getInstance("SHA256withECDSA").run {
                initVerify(KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(publicKey)))
                update("smartqasa_view/v1:$nonce:open".toByteArray())
                verify(Base64.getDecoder().decode(open.getString("signature")))
            })
        }
    }

    @Test fun refreshFailureRetainsTheExistingRegistration() = exercise(signOut = false)
    @Test fun signingOutSuspendsAccessUntilTheSameRegistrationIsVerified() = exercise(signOut = true)

    private fun exercise(signOut: Boolean) = runBlocking {
        Fixture().use { app ->
            MockWebServer().use { server ->
                server.start(InetAddress.getByName("127.0.0.1"), 0)
                val site = checkNotNull(Dashboard.forSetup("http://127.0.0.1:${server.port}/portal?room=hall#light"))
                val identity = DeviceIdentity.load(app, site.origin, null)
                val original = Configuration(site, DisplayMode(Product.kiosk, keepAwake = false, brightness = 47),
                    Vault.seal("old-refresh", site.origin, null), "wifi:Fixture", installId = identity.id,
                    reports = true, localAccess = true, commands = true, remoteDisplay = true, capture = true,
                    remoteUpdates = true, overnight = true, phoneSensors = setOf("phone_power_save"))
                val store = SettingsStore(app)
                store.save(original)
                val alerts = app.getSharedPreferences("alerts", Context.MODE_PRIVATE)
                alerts.edit().putString("origin", site.origin).putString("registration", identity.id)
                    .putBoolean("find", true).putBoolean("messages", false).apply()
                if (signOut) store.signedOut(original)
                val saved = checkNotNull(SettingsStore(app).read())
                assertEquals(!signOut, saved.registered)
                assertEquals(!signOut, saved.deliveryEnabled)
                val prefs = app.getSharedPreferences("view", Context.MODE_PRIVATE)
                // The sign-in issue flag tracks failed attempts separately from the saved choices.
                fun choices() = prefs.all - "issue:${identity.id}"
                val before = choices()
                val session = Session.guarded(saved, site) { check(saved.dashboard.origin == site.origin) }
                for (token in listOf("wrong-account", "right-account")) {
                    val home = Home(identity.id)
                    server.enqueue(MockResponse.Builder().webSocketUpgrade(home).build())
                    val attempt = runCatching { session.verifySignIn(app, token) }
                    if (token == "wrong-account") assertEquals(ViewError.AUTHORIZATION,
                        (attempt.exceptionOrNull() as? ViewFailure)?.reason)
                    else attempt.getOrThrow()
                    home.assertProof(token, identity)
                    assertEquals("/api/websocket", server.takeRequest().url.encodedPath)
                    assertEquals(before, choices())
                }
                val sealed = Vault.seal("new-refresh", site.origin, null)
                val next = checkNotNull(store.afterSignIn(saved, sealed))
                assertEquals(before, choices())
                AlertOptions(app).retainFor(next)
                store.save(next)
                val renewed = checkNotNull(SettingsStore(app).read())
                assertEquals("new-refresh", renewed.openCredential())
                assertEquals(identity.id, renewed.installId)
                assertEquals(site.url, renewed.dashboard.url)
                assertEquals(original.network, renewed.network)
                assertEquals(original.display, renewed.display)
                assertTrue(renewed.localAccess && renewed.reports && renewed.deliveryEnabled)
                assertTrue(AlertOptions(app).enabled(renewed, "find"))
                assertFalse(AlertOptions(app).enabled(renewed, "messages") || renewed.remoteAudio)
                assertEquals(Product.kiosk, renewed.commands && renewed.remoteDisplay && renewed.capture)
                assertEquals(Product.managed, renewed.remoteUpdates && renewed.overnight)
                assertEquals(original.phoneSensors, renewed.phoneSensors)
                store.revoke(identity.id)
                assertNull(store.afterSignIn(renewed, Vault.seal("late-refresh", site.origin, null)))
                assertFalse(checkNotNull(store.read()).registered)
            }
        }
    }
}
