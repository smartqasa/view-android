package com.smartqasa.view

import com.smartqasa.view.browser.Problem
import com.smartqasa.view.connection.ChannelIO
import com.smartqasa.view.connection.ConnectionFailure
import com.smartqasa.view.connection.DeviceIdentity
import com.smartqasa.view.connection.VIEW_API
import com.smartqasa.view.connection.ViewError
import com.smartqasa.view.connection.ViewFailure
import com.smartqasa.view.connection.ViewProtocol
import com.smartqasa.view.mobile.ConnectionTestResult
import com.smartqasa.view.mobile.connectionResult
import com.smartqasa.view.mobile.submitTag
import com.smartqasa.view.mobile.validTagId
import java.io.IOException
import java.net.SocketTimeoutException
import java.security.KeyPairGenerator
import java.security.spec.ECGenParameterSpec
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37])
class SignedSessionTest {
    @Test fun connectionResultsDistinguishRouteAccountAndRegistrationProblems() {
        for (problem in listOf(Problem.NETWORK, Problem.PERMISSION, Problem.NOT_HOME, Problem.LOCAL_ADDRESS))
            assertEquals(ConnectionTestResult.NO_ROUTE, connectionResult(ConnectionFailure(problem)))
        for (problem in listOf(Problem.SESSION, Problem.ACCOUNT))
            assertEquals(ConnectionTestResult.SIGN_IN, connectionResult(ConnectionFailure(problem)))
        for (reason in listOf(ViewError.MISSING, ViewError.AUTHORIZATION, ViewError.REVOKED))
            assertEquals(ConnectionTestResult.REGISTRATION, connectionResult(ViewFailure(reason)))
        assertEquals(ConnectionTestResult.NO_NETWORK, connectionResult(ConnectionFailure(Problem.OFFLINE)))
        assertEquals(ConnectionTestResult.TIMEOUT, connectionResult(SocketTimeoutException()))
        assertEquals(ConnectionTestResult.FAILED, connectionResult(ConnectionFailure(Problem.SERVER)))
        assertEquals(ConnectionTestResult.FAILED, connectionResult(ViewFailure(ViewError.INVALID)))
        assertEquals(ConnectionTestResult.FAILED, connectionResult(IOException()))
        val cancelled = CancellationException("drawer closed")
        assertSame(cancelled, assertFailsWith<CancellationException> { connectionResult(cancelled) })
    }

    @Test fun tagIdsAreSinglePathSegmentsLimitedByUnicodeCodePoints() {
        val symbol = "\uD83D\uDD11"
        for (id in listOf("x", "Entry 2", "Olá", "z".repeat(128), symbol.repeat(128)))
            assertTrue(validTagId(id))
        for (id in listOf("", " ", ".", "..", " entry", "entry\n", "a\tb", "a\u0000b", "a\u007fb",
            "a/b", "a\\b", "a?b", "a#b", "%2F", "a\uD800", "\uDC00b",
            "z".repeat(129), symbol.repeat(128) + "a", symbol.repeat(127) + "ab"))
            assertFalse(validTagId(id))
    }

    private class TagWire(val supportsTags: Boolean = true) : ChannelIO {
        val key = DeviceIdentity(KeyPairGenerator.getInstance("EC").apply {
            initialize(ECGenParameterSpec("secp256r1"))
        }.generateKeyPair())
        val sent = mutableListOf<JSONObject>()
        var scanReply: (JSONObject) -> JSONObject = { it }
        override fun close() = Unit
        override fun binary(data: ByteArray) = error("Unexpected binary")
        override fun send(message: JSONObject) { sent.add(message) }
        override suspend fun read(): JSONObject {
            val reply = JSONObject().put("type", "result").put("id", sent.size).put("success", true)
            return when (sent.size) {
                1 -> reply.put("result", JSONObject().put("nonce", "ab".repeat(32))
                    .put("features", JSONArray().apply { if (supportsTags) put("nfc_tags_v1") }))
                2 -> reply.put("result", JSONObject().put("install_id", key.id))
                3 -> scanReply(reply)
                else -> error("Unexpected retry")
            }
        }

        suspend fun open(subscribe: Boolean = false, name: String? = null) =
            ViewProtocol(this).apply { open(key, subscribe, name) }
    }

    @Test fun onlyAnIndependentAuthorizedSessionCanSubmitOneTag() = runBlocking {
        val wire = TagWire()
        val protocol = wire.open()
        submitTag(protocol, "Front door")
        assertEquals(listOf("challenge", "open", "scan_tag").map { VIEW_API + it },
            wire.sent.map { it.getString("type") })
        assertFalse(wire.sent[1].getBoolean("enroll"))
        assertFalse(wire.sent[1].getBoolean("subscribe"))
        val scan = wire.sent.last()
        assertEquals(setOf("type", "id", "tag_id"), scan.keys().asSequence().toSet())
        assertEquals("Front door", scan.getString("tag_id"))
    }

    @Test fun invalidIdsAndIneligibleSessionsSendNoScan() = runBlocking {
        val wire = TagWire()
        val protocol = wire.open()
        assertFailsWith<IllegalArgumentException> { submitTag(protocol, "../door") }
        assertEquals(2, wire.sent.size)
        val unsupported = TagWire(false)
        val subscribed = TagWire()
        val enrollment = TagWire()
        for (session in listOf(unsupported.open(), subscribed.open(subscribe = true), enrollment.open(name = "Test"))) {
            assertFailsWith<IllegalStateException> { submitTag(session, "door") }
        }
        for (channel in listOf(unsupported, subscribed, enrollment)) assertEquals(2, channel.sent.size)
    }

    @Test fun unrelatedRejectedAndLostRepliesNeverRetryAnAutomation() = runBlocking {
        suspend fun rejected(reason: ViewError, response: (JSONObject) -> JSONObject) {
            val wire = TagWire().apply { scanReply = response }
            val protocol = wire.open()
            val failure = assertFailsWith<ViewFailure> { submitTag(protocol, "entry") }
            assertEquals(reason, failure.reason)
            assertEquals(3, wire.sent.size)
        }
        rejected(ViewError.INVALID) { it.put("type", "event") }
        rejected(ViewError.INVALID) { it.put("id", 2) }
        rejected(ViewError.INVALID) { it.put("success", "true") }
        rejected(ViewError.AUTHORIZATION) {
            it.put("success", false).put("error", JSONObject().put("code", "unauthorized"))
        }
        val wire = TagWire().apply { scanReply = { throw SocketTimeoutException() } }
        val protocol = wire.open()
        assertFailsWith<SocketTimeoutException> { submitTag(protocol, "entry") }
        assertEquals(3, wire.sent.size)
    }
}
