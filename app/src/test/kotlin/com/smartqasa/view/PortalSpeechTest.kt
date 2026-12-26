package com.smartqasa.view

import android.os.Looper
import com.smartqasa.view.assist.PortalSpeech
import com.smartqasa.view.connection.ChannelIO
import com.smartqasa.view.connection.FrontendAuth
import com.smartqasa.view.core.Dashboard
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.json.JSONObject
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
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
    private val home = checkNotNull(Dashboard.forSetup("https://example.org/smartqasa-portal"))

    @Test fun capabilityRequiresApprovedRouteIndependentlyOfProduct() {
        val request = FrontendAuth.Request.Capabilities(4)
        for (approved in listOf(false, true)) {
            val config = JSONObject(request.reply(Product.kiosk, approved)).getJSONObject("bus").getJSONObject("result")
            assertEquals(approved, config.optBoolean("smartqasaPortalVoice"))
            assertEquals(approved, config.has("smartqasaPortalVoiceVolume"))
            assertEquals(approved, config.optBoolean("smartqasaPortalVoiceVolume"))
            assertEquals(approved, config.has("smartqasaPortalVoiceFollowUp"))
            assertEquals(approved, config.optBoolean("smartqasaPortalVoiceFollowUp"))
            assertEquals(approved, config.has("smartqasaPortalVoiceVolumeHold"))
            assertEquals(approved, config.optBoolean("smartqasaPortalVoiceVolumeHold"))
            assertEquals(approved, config.has("smartqasaPortalVoicePlaybackStart"))
            assertEquals(approved, config.optBoolean("smartqasaPortalVoicePlaybackStart"))
            assertTrue(config.getBoolean("hasAssist"))
        }
    }

    private fun request(s: String) = FrontendAuth.request(
        """{"type":"externalBus","payload":{"id":8,"type":"smartqasa/portal_voice","payload":$s}}""")
        as FrontendAuth.Request.Voice

    @Test fun onlyExplicitConversationStartAndOneExactSilentOrSpokenFollowUp() {
        val start = """"action":"start","id":"$token""""
        val reply = """"action":"follow_up","id":"$token""""
        assertEquals(PortalSpeech.Command(token, "start", followUp = true),
            request("""{$start,"followUp":true}""").action)
        assertEquals(PortalSpeech.Command(token, "follow_up"), request("{$reply}").action)
        assertEquals(PortalSpeech.Command(token, "follow_up", "Yes", 67),
            request("""{$reply,"text":"Yes","volume":67}""").action)
        for (value in listOf("false", "null", "1", "\"true\"", "true,\"duration\":45")) {
            assertNull(request("""{$start,"followUp":$value}""").action)
        }
        for (extra in listOf(""""text":"Hello"""", """"volume":100""", """"text":"", "volume":50""",
            """"text":"Hello","volume":1.5""", """"followUp":true""", """"deviceId":"fake"""")) {
            assertNull(request("""{$reply,$extra}""").action)
        }
    }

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
        for (action in listOf("start", "stop", "cancel", "volume_hold", "volume_release")) {
            assertNull(request("""{"action":"$action","id":"$token","volume":42}""").action)
            assertNull(request("""{"action":"$action","id":"$token","text":"invalid"}""").action)
        }
    }

    @Test fun onlyBoundedPayloadsAndNoPageChosenDeviceOrPipeline() {
        for (action in listOf("start", "stop", "cancel", "volume_hold", "volume_release")) {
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

    private fun event(type: String, data: String = "{}", id: Int = 2) =
        """{"id":$id,"type":"event","event":{"type":"$type","data":$data}}"""
    private val started = event("run-start", """{"pipeline":"one","runner_data":{"stt_binary_handler_id":12}}""")
    private val stt = event("stt-start")
    private val end = event("run-end")

    @Test fun silentFollowUpStopsAtEightSecondsAndRepeatedVadCannotMoveTheCaptureLimit() {
        fun advance(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(ms, TimeUnit.MILLISECONDS)
        for (talking in listOf(false, true)) {
            val packets = Channel<JSONObject>(Channel.UNLIMITED)
            fun emit(packet: String) { check(packets.trySend(JSONObject(packet)).isSuccess) }
            var active = false
            var starts = 0
            var listening = false
            var ready: (() -> Unit)? = null
            var eof = 0
            val wire = object : ChannelIO {
                override fun send(message: JSONObject) = Unit
                override suspend fun read() = packets.receive()
                override fun binary(data: ByteArray) { eof++ }
                override fun close() = Unit
            }
            val result = CoroutineScope(Dispatchers.Main.immediate).async {
                try {
                    PortalSpeech.recognize(wire, null, {}, { listening = it != null }, true, { starts++ }) { _, opened ->
                        ready = opened
                        active = true
                        try { awaitCancellation() } finally { active = false }
                    }
                } catch (_: PortalSpeech.NoSpeech) { null }
            }
            emit(started)
            advance(5_000) // Network setup is outside the listening window.
            emit(stt)
            advance(1_250) // The server can be ready before Android's microphone.
            assertFalse(listening)
            checkNotNull(ready).invoke()
            advance(7_999)
            assertTrue(listening)
            assertTrue(active)
            if (talking) emit(event("stt-vad-start")) else emit(event("stt-progress"))
            advance(1)
            if (talking) {
                repeat(6) {
                    assertTrue(active)
                    advance(1_000)
                    emit(event("stt-vad-start"))
                }
                advance(999)
                assertTrue(active)
                advance(1)
                assertEquals(1, eof)
                assertEquals(1, starts)
                emit(event("stt-end", """{"stt_output":{"text":"Next"}}"""))
                emit(end)
            } else {
                assertEquals(0, starts)
                assertEquals(0, eof)
            }
            assertFalse(active)
            assertTrue(result.isCompleted)
            assertEquals(if (talking) "Next" else null, runBlocking { result.await() }?.text)
        }
    }

    @Test fun noWordsAreQuietOnlyForAnActiveFollowUpAndOtherErrorsStillSurface() = runBlocking {
        val empty = event("error", """{"code":"stt-no-text-recognized"}""")
        for (packet in listOf(empty, end, event("stt-end", """{"stt_output":{"text":" "}}"""))) {
            assertFailsWith<PortalSpeech.NoSpeech> {
                PortalSpeech.recognize(Wire(started, stt, packet), null, {}, {}, true) { _, ready -> ready(); awaitCancellation() }
            }
        }
        assertFailsWith<IllegalStateException> {
            PortalSpeech.recognize(Wire(started, stt, empty), null, {}, {}) { _, ready -> ready(); awaitCancellation() }
        }
        val failed = event("error", """{"code":"stt-stream-failed"}""")
        assertFailsWith<IllegalStateException> {
            PortalSpeech.recognize(Wire(started, stt, failed), null, {}, {}, true) { _, ready -> ready(); awaitCancellation() }
        }
        Unit
    }

    @Test fun speechOnlyStopsOnSilenceOrTapAndSendsExactlyOneEof() = runBlocking {
        for (manual in listOf(false, true)) {
            val wire = Wire("""{"type":"result","id":2,"success":true}""", started, stt,
                event("stt-vad-end"), event("stt-end", """{"stt_output":{"text":" Hello "}}"""), end)
            val changes = mutableListOf<Boolean>()
            var verified = false
            val result = PortalSpeech.recognize(wire, if (manual) "one" else null,
                { verified = true }, { changes += it != null; if (manual) it?.invoke() }) { handler, ready ->
                assertTrue(verified)
                assertEquals(12, handler)
                ready()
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
                PortalSpeech.recognize(wire, null, {}, {}) { _, ready -> captures++; ready(); awaitCancellation() }
            }
            assertTrue(captures <= 1)
        }
        assertFailsWith<IllegalStateException> {
            PortalSpeech.recognize(Wire(started, stt), null, { error("gone") }, {}) { _, _ -> throw AssertionError() }
        }
        Unit
    }

    @Test fun speechOutputOnlyUsesSameHomeTtsProxy() = runBlocking {
        // Stale events on the shared recognition socket cannot complete synthesis.
        fun response(url: String) = Wire(end, event("error"),
            event("tts-end", """{"tts_output":{"url":"$url"}}""", id = 3))
        val wire = response("/api/tts_proxy/reply.mp3")
        assertEquals("https://example.org/api/tts_proxy/reply.mp3",
            PortalSpeech.synthesize(wire, home, "one", "Lights on"))
        val request = wire.sent.single()
        assertEquals(3, request.getInt("id"))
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
