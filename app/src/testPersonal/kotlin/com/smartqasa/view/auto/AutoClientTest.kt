package com.smartqasa.view.auto

import com.smartqasa.view.AppLock
import com.smartqasa.view.Configuration
import com.smartqasa.view.connection.ChannelIO
import com.smartqasa.view.connection.DeviceIdentity
import com.smartqasa.view.connection.VIEW_API
import com.smartqasa.view.connection.ViewProtocol
import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.core.DisplayMode
import java.io.IOException
import java.security.KeyPairGenerator
import java.security.spec.ECGenParameterSpec
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37])
class AutoClientTest {
    private fun layout() = JSONObject("""
        {"revision":2,"tabs":[
            {"title":"Favorites","icon":"favorites","mode":"grid","items":[
                {"label":"Garage","entity":"cover.garage","icon":"auto","action":"toggle","confirm":true,
                 "state":"closed","display":"Closed","device_class":"garage","available":true}]},
            {"title":"Status","icon":"status","mode":"list","items":[
                {"label":"Unavailable","entity":"","icon":"auto","action":"status","confirm":false,
                 "state":"unavailable","display":"Unavailable","device_class":"","available":false}]}]}
    """)

    @Test fun acceptsEmptyRegistrationAndRejectsMalformedOrOversizedLayouts() {
        assertTrue(readAutoLayout(JSONObject().put("revision", 0).put("tabs", JSONArray())).tabs.isEmpty())
        assertFailsWith<IllegalArgumentException> { readAutoLayout(layout().put("revision", 0)) }
        val data = layout()
        val items = data.getJSONArray("tabs").getJSONObject(0).getJSONArray("items")
        repeat(6) { items.put(items.getJSONObject(0)) }
        assertFailsWith<IllegalArgumentException> { readAutoLayout(data) }
        val bad = layout()
        bad.getJSONArray("tabs").getJSONObject(0).put("title", "Bad\nlabel")
        assertFailsWith<IllegalArgumentException> { readAutoLayout(bad) }
    }

    @Test fun onlyConfiguredSafeTargetsWithValidStateAndConfirmationCanBeTapped() {
        val config = readAutoLayout(layout())
        assertFailsWith<AutoFailure> { config.tapFields(0, 0, false) }
        assertFailsWith<AutoFailure> { config.tapFields(1, 0, true) }
        assertFailsWith<AutoFailure> { config.tapFields(-1, 0, true) }
        val garage = config.tabs.first().items.first()
        assertFalse(garage.copy(state = "opening").actionable)
        assertFalse(garage.copy(available = false).actionable)
        assertFalse(garage.copy(entity = "lock.entry", action = "open").actionable)
        assertFalse(garage.copy(entity = "light.porch", action = "status", state = "on").actionable)
        assertTrue(garage.copy(entity = "scene.home", action = "run", state = "unknown").actionable)
        val fields = config.tapFields(0, 0, true)
        assertEquals(setOf("tab", "item", "revision", "state", "confirmed"), fields.keys().asSequence().toSet())
        assertEquals("closed", fields.getString("state"))
        assertEquals(2, fields.getInt("revision"))
    }

    @Test fun appLockExceptionBelongsToOneRegisteredHome() {
        val app = RuntimeEnvironment.getApplication()
        val home = Configuration(checkNotNull(Dashboard.forSetup("https://example.org")),
            DisplayMode(), "sealed", installId = "one")
        assertTrue(AppLock.carAllowed(app, home))
        val prefs = app.getSharedPreferences("app_lock", 0)
        prefs.edit().putBoolean("enabled", true).apply()
        assertFalse(AppLock.carAllowed(app, home))
        prefs.edit().putString("auto_install", "one").apply()
        assertTrue(AppLock.carAllowed(app, home))
        assertFalse(AppLock.carAllowed(app, home.copy(installId = "two")))
        assertFalse(AppLock.carAllowed(app, home.copy(installId = null)))
    }

    private class Wire(val feature: Boolean = true, val answer: (JSONObject) -> JSONObject) : ChannelIO {
        val sent = mutableListOf<JSONObject>()
        val key = DeviceIdentity(KeyPairGenerator.getInstance("EC").apply {
            initialize(ECGenParameterSpec("secp256r1"))
        }.generateKeyPair())

        override fun close() = Unit
        override fun binary(data: ByteArray) = error("Unexpected binary")
        override fun send(message: JSONObject) { sent.add(message) }
        override suspend fun read(): JSONObject {
            val reply = JSONObject().put("type", "result").put("success", true).put("id", sent.size)
            return when (sent.size) {
                1 -> reply.put("result", JSONObject().put("nonce", "ab".repeat(32))
                    .put("features", JSONArray().apply { if (feature) put("android_auto_v1") }))
                2 -> reply.put("result", JSONObject().put("install_id", key.id))
                3 -> answer(reply)
                else -> error("Unexpected retry")
            }
        }

        suspend fun open(subscribe: Boolean = false) = ViewProtocol(this).also { it.open(key, subscribe) }
    }

    @Test fun fetchUsesNewNonSubscribingProofAndRejectsUnsupportedHomes() = runBlocking {
        val wire = Wire { it.put("result", layout()) }
        val config = readAutoLayout(wire.open().carRequest())
        assertEquals(2, config.revision)
        assertFalse(wire.sent[1].getBoolean("subscribe"))
        assertFalse(wire.sent[1].getBoolean("enroll"))
        assertEquals(VIEW_API + "auto_get", wire.sent[2].getString("type"))
        for (subscribed in listOf(false, true)) {
            val denied = Wire(feature = subscribed) { error("No access") }
            assertFailsWith<AutoFailure> { denied.open(subscribed).carRequest() }
            assertEquals(2, denied.sent.size)
        }
    }

    @Test fun staleOrLostAcknowledgmentsNeverRetryOrShowServerDetails() = runBlocking {
        val stale = Wire {
            it.put("success", false).put("error", JSONObject().put("code", "conflict").put("message", "private"))
        }
        val config = readAutoLayout(layout())
        val error = assertFailsWith<AutoFailure> { stale.open().carRequest(config.tapFields(0, 0, true)) }
        assertFalse("private" in error.message)
        assertEquals(VIEW_API + "auto_tap", stale.sent.last().getString("type"))
        val lost = Wire { throw IOException() }
        assertFailsWith<IOException> { lost.open().carRequest(config.tapFields(0, 0, true)) }
        assertEquals(3, lost.sent.size)
    }
}
