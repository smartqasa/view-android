package com.smartqasa.view

import com.smartqasa.view.assist.PortalSpeech
import com.smartqasa.view.connection.ChannelIO
import com.smartqasa.view.connection.FrontendAuth
import com.smartqasa.view.core.Dashboard
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.json.JSONObject
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37])
class PortalSpeechTest {
    private val token = "ab01".repeat(8)
    private val home = checkNotNull(Dashboard.forSetup("https://example.org/smartqasa-dash"))

    @Test fun capabilityRequiresApprovedRouteIndependentlyOfProduct() {
        val request = FrontendAuth.Request.Capabilities(4)
        for (approved in listOf(false, true)) {
            val config = JSONObject(request.reply(Product.kiosk, approved)).getJSONObject("bus").getJSONObject("result")
            assertEquals(approved, config.optBoolean("smartqasaPortalVoice"))
            assertEquals(approved, config.has("smartqasaPortalVoiceVolume"))
            assertEquals(approved, config.optBoolean("smartqasaPortalVoiceVolume"))
            assertTrue(config.getBoolean("hasAssist"))
        }
    }

    private fun request(s: String) = FrontendAuth.request(
        """{"type":"externalBus","payload":{"id":8,"type":"smartqasa/portal_voice","payload":$s}}""")
        as FrontendAuth.Request.Voice

    @Test fun volumeAcceptsOnlyIntegerPercentAndTheExactReplyFields() {
        val speak = """"action":"speak","id":"$token","text":"Hello""""
        val change = """"action":"volume","id":"$token""""
        assertEquals(PortalSpeech.Command(token, "speak", "Hello"), request("{$speak}").action)
        assertNull(request("{$change}").action)
        for (fields in listOf(speak, change)) {
            for (value in listOf(0, 1, 50, 100)) {
                assertEquals(value, request("""{$fields,"volume":$value}""").action?.volume)
            }
            for (value in listOf("-1", "101", "2.5", "50.0", "true", "null", "\"43\"", "[]", "{}")) {
                assertNull(request("""{$fields,"volume":$value}""").action, value)
            }
            assertNull(request("""{$fields,"volume":50,"channel":"alarm"}""").action)
        }
        assertNull(request("""{$change,"volume":0,"text":"not allowed"}""").action)
        for (action in listOf("start", "stop", "cancel")) {
            assertNull(request("""{"action":"$action","id":"$token","volume":42}""").action)
        }
    }

    @Test fun onlyBoundedPayloadsAndNoPageChosenDeviceOrPipeline() {
        for (action in listOf("start", "stop", "cancel")) {
            val message = request("""{"action":"$action","id":"$token"}""")
            assertEquals(PortalSpeech.Command(token, action), message.action)
            assertTrue(JSONObject(message.reply(true)).getJSONObject("bus").getJSONObject("result").getBoolean("ok"))
        }
        val words = """\u0041""".repeat(1000)
        assertEquals("A".repeat(1000), request("""{"action":"speak","id":"$token","text":"$words"}""").action?.text)
        for (extra in listOf(
            """{"action":"start","id":"${token.uppercase()}"}""",
            """{"action":"start","id":"bad"}""",
            """{"action":"start","id":"$token","text":"a"}""",
            """{"action":"start","id":"$token","deviceId":"fake"}""",
            """{"action":"start","id":"$token","pipeline":"fake"}""",
            """{"action":"intent","id":"$token"}""",
            """{"action":"speak","id":"$token","text":"$words!"}""",
            """{"action":"speak","id":"$token","text":" "}""",
            """{"action":"speak","id":"$token","text":false}""",
            """{"action":"speak","id":"$token"}""",
        )) {
            val message = request(extra)
            assertNull(message.action)
            assertFalse(JSONObject(message.reply(false)).getJSONObject("bus").getJSONObject("result").getBoolean("ok"))
        }
    }

    private class Wire(vararg packets: String) : ChannelIO {
        val sent = mutableListOf<JSONObject>()
        val audio = mutableListOf<ByteArray>()
        private val queue = packets.iterator()
        override fun send(message: JSONObject) { sent += message }
        override suspend fun read(): JSONObject {
            yield()
            return JSONObject(queue.next())
        }
        override fun binary(data: ByteArray) { audio += data }
        override fun close() = Unit
    }

    private fun event(type: String, data: String = "{}") =
        """{"id":2,"type":"event","event":{"type":"$type","data":$data}}"""
    private val started = event("run-start", """{"pipeline":"one","runner_data":{"stt_binary_handler_id":12}}""")
    private val stt = event("stt-start")
    private val end = event("run-end")

    @Test fun speechOnlyStopsOnSilenceOrTapAndSendsExactlyOneEof() = runBlocking {
        for (manual in listOf(false, true)) {
            val wire = Wire("""{"type":"result","id":2,"success":true}""", started, stt,
                event("stt-vad-end"), event("stt-end", """{"stt_output":{"text":" Hello "}}"""), end)
            val changes = mutableListOf<Boolean>()
            var verified = false
            var stop: (() -> Unit)? = null
            val result = PortalSpeech.recognize(wire, if (manual) "one" else null,
                { verified = true }, { changes += it != null; stop = it }) { handler ->
                assertTrue(verified)
                assertEquals(12, handler)
                if (manual) stop?.invoke()
                awaitCancellation()
            }
            assertEquals(listOf(true, false), changes)
            assertEquals(PortalSpeech.Transcript("Hello", "one"), result)
            assertContentEquals(byteArrayOf(12), wire.audio.single())
            val request = wire.sent.single()
            assertEquals("stt", request.getString("start_stage"))
            assertEquals("stt", request.getString("end_stage"))
            assertEquals(manual, request.has("pipeline"))
            assertEquals(16000, request.getJSONObject("input").getInt("sample_rate"))
            assertFalse(request.has("device_id"))
        }
    }

    @Test fun malformedOrFailedRecognitionCannotStartAnotherCapture() = runBlocking {
        for (wire in listOf(Wire(stt), Wire(event("error")), Wire(started, stt, stt),
            Wire(started, stt, event("stt-end", """{"stt_output":{"text":" "}}""")),
            Wire(started, stt, end), Wire("""{"type":"result","id":2,"success":false}"""))) {
            var captures = 0
            assertFailsWith<IllegalStateException> {
                PortalSpeech.recognize(wire, null, {}, {}) { captures++ }
            }
            assertTrue(captures <= 1)
        }
        assertFailsWith<IllegalStateException> {
            PortalSpeech.recognize(Wire(started, stt), null, { error("gone") }, {}) { throw AssertionError() }
        }
        Unit
    }

    @Test fun speechOutputOnlyUsesSameHomeTtsProxy() = runBlocking {
        fun response(url: String) = Wire(event("tts-end", """{"tts_output":{"url":"$url"}}"""), end)
        val wire = response("/api/tts_proxy/reply.mp3")
        assertEquals("https://example.org/api/tts_proxy/reply.mp3",
            PortalSpeech.synthesize(wire, home, "one", "Lights on"))
        val request = wire.sent.single()
        assertEquals("tts", request.getString("start_stage"))
        assertEquals("tts", request.getString("end_stage"))
        assertEquals("one", request.getString("pipeline"))
        assertEquals("Lights on", request.getJSONObject("input").getString("text"))
        assertFailsWith<IllegalStateException> {
            PortalSpeech.synthesize(response("https://other.example.org/api/tts_proxy/bad"), home, null, "Hello")
        }
        Unit
    }
}
