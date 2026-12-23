package com.smartqasa.view.mobile

import android.content.Context
import android.media.AudioAttributes
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.smartqasa.view.Configuration
import com.smartqasa.view.SettingsStore
import org.json.JSONObject

/** Main-thread owner of a short-lived Android speech engine. No volume or DND changes. */
internal class NotificationSpeech(context: Context) {
    private val app = context.applicationContext
    private val store = SettingsStore(app)
    private val options = AlertOptions(app)
    private val main = Handler(Looper.getMainLooper())
    private val queue = ArrayDeque<Announcement>()
    private var engine: TextToSpeech? = null
    private var home: Configuration? = null
    private var generation = 0L
    private var playing: String? = null
    private val timeout = Runnable { close() }

    internal class Announcement(val text: String, val usage: Int) {
        val received = SystemClock.elapsedRealtime()

        companion object {
            fun parse(data: JSONObject): Announcement? {
                val text = data.opt("tts_text") as? String ?: return null
                if (text.isBlank() || text.length > 4000) return null
                val usage = when (data.opt("media_stream")) {
                    null, "music_stream" -> AudioAttributes.USAGE_MEDIA
                    "alarm_stream" -> AudioAttributes.USAGE_ALARM
                    else -> return null
                }
                return Announcement(text, usage)
            }
        }
    }

    private fun approved() = store.read()?.takeIf {
        it.deliveryEnabled && options.enabled(it, "messages") &&
            options.enabled(it, "speech") && options.permitted()
    }

    /** Success means queued. Android's installed TTS engine controls actual playback. */
    fun speak(data: JSONObject): Boolean {
        val next = Announcement.parse(data) ?: return false
        val current = approved() ?: run { close(); return false }
        if (home?.sameDelivery(current) == false) close()
        if (queue.size >= 4) return false
        queue.addLast(next)
        if (engine != null) return true
        home = current
        val starting = ++generation
        main.postDelayed(timeout, 10_000L)
        try {
            engine = TextToSpeech(app) { status ->
                main.post {
                    if (generation != starting) return@post
                    if (status == TextToSpeech.SUCCESS) advance() else close()
                }
            }
        } catch (_: RuntimeException) {
            close()
            return false
        }
        return true
    }

    private fun advance() {
        main.removeCallbacks(timeout)
        val voice = engine ?: return
        val registered = home ?: return close()
        val next = queue.firstOrNull() ?: return close()
        if (approved()?.sameDelivery(registered) != true ||
            SystemClock.elapsedRealtime() - next.received > 60_000L) return close()
        val id = (++generation).toString()
        playing = id
        val audio = AudioAttributes.Builder().setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .setUsage(next.usage).build()
        try {
            if (voice.setOnUtteranceProgressListener(listener) != TextToSpeech.SUCCESS ||
                voice.setAudioAttributes(audio) != TextToSpeech.SUCCESS ||
                voice.speak(next.text, TextToSpeech.QUEUE_ADD, null, id) != TextToSpeech.SUCCESS) return close()
            main.postDelayed(timeout, 300_000L)
        } catch (_: RuntimeException) {
            close()
        }
    }

    private val listener = object : UtteranceProgressListener() {
        override fun onStart(utteranceId: String?) = Unit
        override fun onDone(utteranceId: String?) = finished(utteranceId)
        @Deprecated("Required by Android")
        override fun onError(utteranceId: String?) = finished(utteranceId)
        override fun onStop(utteranceId: String?, interrupted: Boolean) = finished(utteranceId)

        private fun finished(id: String?) {
            main.post {
                if (id == null || playing != id) return@post
                playing = null
                queue.removeFirst()
                advance()
            }
        }
    }

    /** A late command from a replaced registration must not silence its successor. */
    fun stop(home: Configuration) {
        if (this.home?.sameDelivery(home) == true) close()
    }

    fun close() {
        generation++
        main.removeCallbacks(timeout)
        playing = null
        home = null
        queue.clear()
        engine?.let {
            runCatching { it.stop() }
            runCatching { it.shutdown() }
        }
        engine = null
    }
}
