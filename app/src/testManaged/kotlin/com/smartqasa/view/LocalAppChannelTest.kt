package com.smartqasa.view

import com.smartqasa.view.apps.LocalAppChannel
import com.smartqasa.view.apps.AppDelivery
import com.smartqasa.view.apps.Refusal
import com.smartqasa.view.connection.Session
import com.smartqasa.view.connection.VIEW_API
import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.core.DisplayMode
import com.smartqasa.view.core.HomeNetwork
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import com.smartqasa.view.connection.ChannelIO
import com.smartqasa.view.connection.DeviceIdentity
import com.smartqasa.view.connection.LocalAppChallenge
import com.smartqasa.view.connection.ViewProtocol
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import org.json.JSONArray
import org.json.JSONObject
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import kotlin.test.*

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37])
class LocalAppChannelTest {
    private fun pair(curve: String = "secp256r1") = KeyPairGenerator.getInstance("EC").apply {
        initialize(ECGenParameterSpec(curve))
    }.generateKeyPair()
    private val server = pair()
    private val tablet = pair()
    private val device = DeviceIdentity(tablet)
    private val challenge = "ba".repeat(32)
    private val prefs get() = RuntimeEnvironment.getApplication().getSharedPreferences("servers", 0)
    private fun key(pair: KeyPair) = Base64.getEncoder().encodeToString(pair.public.encoded)
    private fun open(nonce: String = challenge, home: KeyPair = server, id: String = device.id) =
        LocalAppChannel(prefs, LocalAppChallenge(device, nonce, key(home)), id)

    private fun reply(request: LocalAppChannel.Request, body: String, issuer: KeyPair = server,
        nonce: String = challenge, id: String = device.id): JSONObject {
        val digest = MessageDigest.getInstance("SHA-256").digest(request.fields.getString("body").toByteArray())
            .toHexString()
        val signature = Signature.getInstance("SHA256withECDSA").run {
            initSign(issuer.private)
            update("smartqasa_view/v1:apps:reply:$nonce:$id:$digest:$body".toByteArray())
            sign()
        }
        return JSONObject().put("body", body).put("signature", Base64.getEncoder().encodeToString(signature))
    }

    @Test fun authenticatesExactRequestBytesAndPinsOnlyThisDeviceRegistration() {
        val channel = open()
        val fields = JSONObject().put("enabled", true)
        val request = channel.request("apk_state", fields)
        val wire = request.fields
        assertEquals(2, wire.length())
        val text = wire.getString("body")
        val data = JSONObject(text)
        assertEquals(1, data.getInt("seq"))
        assertTrue(data.getString("nonce").matches(Regex("[0-9a-f]{32}")))
        assertEquals("apk_state", data.getString("command"))
        assertEquals(fields.toString(), data.getJSONObject("fields").toString())
        assertTrue(Signature.getInstance("SHA256withECDSA").run {
            initVerify(tablet.public)
            update("smartqasa_view/v1:apps:request:$challenge:${device.id}:$text".toByteArray())
            verify(Base64.getDecoder().decode(wire.getString("signature")))
        })
        assertNull(prefs.getString(device.id, null))
        assertEquals("null", channel.verify(request, reply(request, "null")))
        channel.pin()
        assertEquals(key(server), prefs.getString(device.id, null))
        open(nonce = "a0".repeat(32)).pin()
        assertFailsWith<Refusal> { open(home = pair()) }
        assertFailsWith<Refusal> { open(id = "ab".repeat(32)) }
        assertFailsWith<Refusal> { open(nonce = "no") }
        assertEquals(key(server), prefs.getString(device.id, null))
    }

    @Test fun rejectsUntrustedRepliesAndReplayEvenIfTheHomeRepeatsItsChallenge() {
        val local = open()
        val fields = JSONObject().put("request_id", "a".repeat(32))
        val request = local.request("apk_commit", fields)
        val next = local.request("apk_commit", fields)
        assertEquals(2, JSONObject(next.fields.getString("body")).getInt("seq"))
        val reconnect = open().request("apk_commit", fields)
        val yes = """{"authorized":true}"""
        val valid = reply(request, yes)
        assertEquals(yes, local.verify(request, valid))
        assertFailsWith<Refusal> { local.verify(next, valid) }
        assertFailsWith<Refusal> { local.verify(reconnect, valid) }
        for (invalid in listOf(JSONObject(yes), reply(request, yes, issuer = pair()),
            reply(request, yes, nonce = "bc".repeat(32)), reply(request, yes, id = "0".repeat(64)),
            reply(request, "null").put("body", yes), reply(request, yes).put("signature", "BAD"),
            reply(request, yes).put("url", "https://other.example.org/app.apk"))) {
            assertFailsWith<Refusal> { local.verify(request, invalid) }
        }
        assertFalse(prefs.contains(device.id))
    }

    @Test fun refusesUnsupportedHomeKeysOrSimultaneousKeyReplacement() {
        assertFailsWith<Refusal> { open(home = pair("secp384r1")) }
        val first = open()
        val competing = open(home = pair())
        first.pin()
        assertFailsWith<Refusal> { competing.pin() }
        assertEquals(key(server), prefs.getString(device.id, null))
    }

    @Test fun realExtensionRejectsUnsignedClaimAndDoesNotSendInventory() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        val admin = ComponentName(app, "com.smartqasa.view.mobile.ViewAdmin")
        shadowOf(app.getSystemService(DevicePolicyManager::class.java)).apply {
            setActiveAdmin(admin)
            setDeviceOwner(admin)
        }
        val site = checkNotNull(Dashboard.forSetup("http://ha.local:8123"))
        val config = Configuration(site, DisplayMode(kiosk = true), "credential", network = HomeNetwork.wifi("Lab"),
            installId = device.id, localAccess = true).copy(manageApps = true)
        val session = Session.guarded(config, site) { check(config.appRoute("wifi:Lab") === site) }
        val sent = Channel<JSONObject>(Channel.UNLIMITED)
        val features = JSONArray().put("device_permissions").put("managed_apks").put("managed_app_removal")
            .put("managed_apps_lan_v1")
        val transport = object : ChannelIO {
            var uploaded = false
            override fun send(message: JSONObject) { check(sent.trySend(message).isSuccess) }
            override suspend fun read(): JSONObject {
                val id = sent.receive().getInt("id")
                val result = JSONObject().put("features", features)
                if (id == 1) result.put("nonce", challenge).put("apps_key", key(server))
                else result.put("install_id", device.id)
                return JSONObject().put("type", "result").put("id", id).put("success", true).put("result", result)
            }
            override fun binary(data: ByteArray) { uploaded = true }
            override fun close() = Unit
        }
        val protocol = ViewProtocol(transport)
        protocol.open(device, subscribe = true)
        val extension = assertNotNull(AppDelivery.attach(this, app, protocol, session, { config }, { true }))
        suspend fun receive(expected: String, answer: JSONObject? = null): JSONObject {
            val message = withTimeout(3_000) { sent.receive() }
            assertEquals(VIEW_API + "apk_local", message.getString("type"))
            val serialized = message.getString("body")
            val body = JSONObject(serialized)
            assertEquals(expected, body.getString("command"))
            val request = LocalAppChannel.Request(message, MessageDigest.getInstance("SHA-256")
                .digest(serialized.toByteArray()).toHexString())
            val result = answer ?: reply(request, "null")
            assertTrue(extension.result(message.getInt("id"), JSONObject().put("success", true).put("result", result)))
            yield()
            return body.getJSONObject("fields")
        }
        try {
            receive("apk_state")
            receive("apk_removal_state")
            assertEquals(key(server), app.getSharedPreferences("app_home_keys", 0).getString(device.id, null))
            val invite = JSONObject().put("kind", "managed_app_removal").put("request_id", "f".repeat(32))
            assertTrue(extension.event(invite))
            receive("apk_removal_claim", JSONObject().put("operation", "list").put("handler_id", 1))
            val failure = receive("apk_removal_result")
            assertEquals("failed", failure.getString("stage"))
            assertEquals("denied", failure.getString("error"))
            assertFalse(transport.uploaded)
            assertTrue(extension.event(invite))
        } finally {
            extension.close()
        }
        assertTrue(sent.tryReceive().isFailure)
    }

    @Test fun onlyAnOpenedNegotiatedSubscriptionOffersAHomeKey() = runBlocking {
        for (feature in listOf(false, true)) for (grant in listOf(false, true)) for (sub in listOf(false, true)) {
            val features = JSONArray().put("managed_apks")
            if (grant) features.put("device_permissions")
            if (feature) features.put("managed_apps_lan_v1")
            val wire = object : ChannelIO {
                var id = 0
                override fun send(message: JSONObject) { id = message.getInt("id") }
                override suspend fun read() = JSONObject().put("type", "result").put("success", true)
                    .put("id", id).put("result", JSONObject().put("features", features).apply {
                        if (id == 1) put("nonce", challenge).put("apps_key", key(server))
                        else put("install_id", device.id)
                    })
                override fun binary(data: ByteArray) = error("Unexpected binary")
                override fun close() = Unit
            }
            val protocol = ViewProtocol(wire)
            protocol.open(device, subscribe = sub)
            assertEquals(feature && sub && grant, protocol.localAppChallenge != null)
            protocol.localAppChallenge?.let {
                assertEquals(device, it.device)
                assertEquals(challenge, it.nonce)
                assertEquals(key(server), it.homeKey)
            }
        }
    }
}
