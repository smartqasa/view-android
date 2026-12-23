package com.smartqasa.view.assist

import android.os.SystemClock
import com.smartqasa.view.connection.ChannelIO
import com.smartqasa.view.core.Dashboard
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.json.JSONObject

/** Portal owns the conversation. These two single-stage runs can never dispatch an intent. */
internal object PortalSpeech {
    const val TYPE = "smartqasa/portal_voice"
    private val token = Regex("[a-f0-9]{32}")

    private const val START_WINDOW_MS = 8_000L
    private const val CAPTURE_LIMIT_MS = 15_000L
    class NoSpeech : Exception()
    data class Command(val id: String, val action: String, val text: String? = null,
        val volume: Int? = null, val followUp: Boolean = false)
    data class Transcript(val text: String, val pipeline: String?)

    fun parse(message: JSONObject): Command? {
        if (message.length() != 3 || message.opt("type") != TYPE) return null
        val payload = message.optJSONObject("payload") ?: return null
        val id = payload.opt("id") as? String ?: return null
        if (!token.matches(id)) return null
        val volume = if (payload.has("volume")) {
            (payload.opt("volume") as? Int)?.takeIf { it in 0..100 } ?: return null
        } else null
        return when (val action = payload.opt("action") as? String) {
            "start" -> when {
                payload.length() == 2 -> Command(id, action)
                payload.length() == 3 && payload.opt("followUp") == true -> Command(id, action, followUp = true)
                else -> null
            }
            "stop", "cancel", "volume_hold", "volume_release" ->
                Command(id, action).takeIf { payload.length() == 2 }
            "speak", "follow_up" -> {
                if (action == "follow_up") {
                    if (payload.length() == 2) return Command(id, action)
                    if (volume == null) return null
                }
                val text = payload.opt("text") as? String ?: return null
                val fields = if (volume == null) 3 else 4
                Command(id, action, text, volume).takeIf {
                    payload.length() == fields && text.length <= 1000 && text.isNotBlank()
                }
            }
            "volume" -> Command(id, action, volume = volume).takeIf { volume != null && payload.length() == 3 }
            else -> null
        }
    }

    // Only the two stages of this one utterance share an authenticated socket.
    private const val RECOGNITION = 2
    private const val SYNTHESIS = 3

    private fun stage(id: Int, name: String, pipeline: String?, input: JSONObject) =
        JSONObject().put("id", id).put("type", "assist_pipeline/run")
            .put("start_stage", name).put("end_stage", name)
            .put("pipeline", pipeline).put("input", input)

    private suspend fun ChannelIO.nextEvent(id: Int, followUp: Boolean = false): JSONObject {
        while (true) {
            val packet = read()
            if (packet.opt("id") != id) continue
            when (packet.opt("type")) {
                "result" -> check(packet.opt("success") == true)
                "event" -> return packet.getJSONObject("event").also {
                    if (it.opt("type") == "error") {
                        if (followUp && it.optJSONObject("data")?.opt("code") == "stt-no-text-recognized")
                            throw NoSpeech()
                        error("Pipeline failed")
                    }
                }
            }
        }
    }

    suspend fun recognize(
        wire: ChannelIO, preferred: String?, verify: suspend () -> Unit,
        listening: ((() -> Unit)?) -> Unit, followUp: Boolean = false, speech: () -> Unit = {},
        capture: suspend (Int, () -> Unit) -> Unit,
    ): Transcript = coroutineScope {
        wire.send(stage(RECOGNITION, "stt", preferred, JSONObject().put("sample_rate", 16_000)))
        var pipeline = preferred
        var handler: Int? = null
        var started = false
        var openedAt = 0L
        var heardSpeech = false
        var mic: Job? = null
        var timer: Job? = null
        var words: String? = null
        fun finish(eof: Boolean) {
            val recording = mic ?: return
            mic = null
            recording.cancel()
            timer?.cancel()
            listening(null)
            if (eof) wire.binary(Pipeline.audio(checkNotNull(handler)))
        }
        while (true) {
            val event = wire.nextEvent(RECOGNITION, followUp && started)
            val data = event.optJSONObject("data")
            when (event.getString("type")) {
                "run-start" -> {
                    check(handler == null)
                    handler = data?.optJSONObject("runner_data")?.opt("stt_binary_handler_id") as? Int
                    check(checkNotNull(handler) in 0..255)
                    (data?.opt("pipeline") as? String)?.let {
                        check(it.matches(Regex("[a-zA-Z0-9_-]{1,128}")) && (preferred == null || preferred == it))
                        pipeline = it
                    }
                }
                "stt-start" -> {
                    check(!started)
                    started = true
                    val channel = checkNotNull(handler)
                    verify()
                    // STT is ready on the server. Wait for Android to open the microphone
                    // before showing Listening or spending any of the speaking window.
                    val ready = CompletableDeferred<Unit>()
                    mic = launch {
                        capture(channel) { ready.complete(Unit) }
                        check(ready.isCompleted)
                    }
                    withTimeout(5_000) { ready.await() }
                    openedAt = SystemClock.elapsedRealtime()
                    // One deadline from listening. Further VAD or audio events never restart it.
                    timer = launch {
                        if (followUp) {
                            delay(START_WINDOW_MS)
                            if (!heardSpeech) throw NoSpeech()
                            delay(CAPTURE_LIMIT_MS - (SystemClock.elapsedRealtime() - openedAt))
                        } else delay(30_000)
                        finish(true)
                    }
                    listening { finish(true) }
                }
                "stt-vad-start" -> if (followUp && mic != null && !heardSpeech &&
                    SystemClock.elapsedRealtime() - openedAt < START_WINDOW_MS) {
                    heardSpeech = true
                    speech()
                }
                "stt-vad-end" -> finish(true)
                "stt-end" -> {
                    check(started && words == null)
                    finish(false)
                    words = (data?.optJSONObject("stt_output")?.opt("text") as? String)?.trim()
                    if (followUp && words.isNullOrBlank()) throw NoSpeech()
                    check(!words.isNullOrBlank() && words.length <= 4_000)
                }
                "run-end" -> break
            }
        }
        if (followUp && started && words == null) throw NoSpeech()
        Transcript(checkNotNull(words), pipeline)
    }

    suspend fun synthesize(wire: ChannelIO, site: Dashboard, pipeline: String?, text: String): String {
        wire.send(stage(SYNTHESIS, "tts", pipeline, JSONObject().put("text", text)))
        while (true) {
            val event = wire.nextEvent(SYNTHESIS)
            when (event.getString("type")) {
                "tts-end" -> return checkNotNull(Pipeline.speechUrl(site,
                    event.getJSONObject("data").getJSONObject("tts_output").getString("url")))
                "run-end" -> error("No spoken reply")
            }
        }
    }
}
