package com.smartqasa.view.assist

import android.Manifest
import android.content.pm.PackageManager
import android.webkit.WebView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.smartqasa.view.browser.DashPower
import com.smartqasa.view.connection.Session
import com.smartqasa.view.mobile.Delivery
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/** A trusted dock click starts a single utterance or a bounded foreground conversation. */
internal class PortalVoice(
    private val activity: AppCompatActivity,
    private val audio: PortalAudio = DeviceAudio(activity),
    private val assistDevice: (Session) -> String? = Delivery::assistDevice,
) {
    private companion object {
        const val MAX_FOLLOW_UPS = 5
        const val CONVERSATION_LIMIT_MS = 180_000L
    }

    private var turn: Turn? = null
    private var permissionResult: CompletableDeferred<Boolean>? = null
    private val permission = activity.registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        val result = permissionResult
        permissionResult = null
        result?.complete(it)
    }

    fun request(
        action: PortalSpeech.Command, page: WebView, session: Session, current: () -> Boolean,
        reply: (Boolean) -> Unit, dispatch: (JSONObject) -> Unit,
    ) {
        val active = turn
        if (action.action != "start") {
            if (active == null || active.id != action.id || active.page !== page) return reply(false)
            if (action.action == "cancel") {
                close()
                return reply(true)
            }
            if (!active.visible()) return reply(false)
            return reply(active.handle(action))
        }
        if (active != null || permissionResult != null || !current()) return reply(false)
        val next = Turn(action.id, action.followUp, page, session, current, reply, dispatch)
        turn = next
        next.job.start()
    }

    fun routeChanged(url: String) {
        if (turn?.url != url) close()
    }

    fun pause() {
        // Android's own permission prompt takes focus. No microphone exists at that stage.
        if (turn?.askingPermission != true) close()
    }

    fun close() {
        val active = turn ?: return
        active.finish("ended")
        active.job.cancel()
    }

    private inner class Turn(
        val id: String, private val followUp: Boolean, val page: WebView,
        private val session: Session, private val current: () -> Boolean,
        private val reply: (Boolean) -> Unit, private val dispatch: (JSONObject) -> Unit,
    ) {
        val url = page.url
        val job = activity.lifecycleScope.launch(start = CoroutineStart.LAZY) { run() }
        var askingPermission = false
        private var accepted = false
        private var stop: (() -> Unit)? = null
        private var answer: CompletableDeferred<PortalSpeech.Command>? = null
        private var canSpeak = false
        private var speaking = false

        fun visible() = turn === this && current() && url == page.url && DashPower.onDash(session.site, url)

        fun handle(action: PortalSpeech.Command) = when (action.action) {
            "stop" -> stop?.invoke() != null
            "speak", "follow_up" -> acceptAnswer(action)
            "volume" -> speaking && action.volume != null && audio.volume(action.volume)
            else -> false
        }

        private fun acceptAnswer(action: PortalSpeech.Command): Boolean {
            val pending = answer ?: return false
            if (action.action == "follow_up" && !followUp) return false
            if (action.text != null) {
                if (!canSpeak || !audio.volume(action.volume ?: 100)) return false
                speaking = true
            } else if (action.action != "follow_up") return false
            answer = null
            return pending.complete(action)
        }

        private fun event(state: String) = JSONObject().put("id", id).put("state", state)

        fun finish(state: String) {
            if (turn !== this) return
            turn = null
            stop = null
            audio.stop()
            if (accepted) dispatch(event(state)) else reply(false)
        }

        private suspend fun verify(start: Boolean = false) {
            check(visible())
            val script = "location.origin === " + JSONObject.quote(session.site.origin) +
                " && window.__viewPortalVoiceCheck?.(" + JSONObject.quote(id) + ",$start,$followUp)"
            val ok = withTimeoutOrNull(1_500) {
                suspendCancellableCoroutine { result ->
                    page.evaluateJavascript(script) { if (result.isActive) result.resume(it == "true") }
                }
            }
            check(ok == true && visible())
        }

        private suspend fun authorize() {
            if (activity.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) return
            askingPermission = true
            val grant = CompletableDeferred<Boolean>()
            permissionResult = grant
            try {
                try {
                    permission.launch(Manifest.permission.RECORD_AUDIO)
                } catch (e: RuntimeException) {
                    permissionResult = null
                    throw e
                }
                val granted = withTimeout(60_000) { grant.await() }
                // onActivityResult can precede onResume and the window regaining focus.
                withTimeout(2_000) { while (!visible()) delay(50) }
                verify()
                check(granted && activity.checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
                    PackageManager.PERMISSION_GRANTED)
            } finally {
                askingPermission = false
            }
        }

        private suspend fun run() {
            try {
                verify(start = true)
                accepted = true
                reply(true)
                authorize()
                coroutineScope {
                    val guard = launch {
                        while (isActive) {
                            delay(500)
                            verify()
                        }
                    }
                    try {
                        if (followUp) withTimeoutOrNull(CONVERSATION_LIMIT_MS) { converse() }
                        else converse()
                    } finally {
                        guard.cancel()
                    }
                }
                finish("ended")
            } catch (_: PortalSpeech.NoSpeech) {
                finish("ended")
            } catch (e: Exception) {
                if (e is CancellationException && e !is TimeoutCancellationException) throw e
                finish("error")
            } finally {
                finish("ended")
            }
        }

        private suspend fun converse() {
            val options = AssistOptions.read(activity, session.config)
            canSpeak = options.speak
            // Recheck the authenticated subscription at each handoff. Never cache the area.
            fun deviceId() = if (options.area) assistDevice(session) else null
            for (index in 0..MAX_FOLLOW_UPS) {
                val reopening = index != 0
                if (reopening) {
                    // Never start another permission prompt or use a stale document after playback.
                    verify()
                    if (activity.checkSelfPermission(Manifest.permission.RECORD_AUDIO) !=
                        PackageManager.PERMISSION_GRANTED) return
                    dispatch(event("follow_up"))
                }
                val transcript = withTimeout(75_000) {
                    audio.listen(session, options.pipeline?.id, { verify() }, reopening,
                        { dispatch(event("speech")) }) { end ->
                        stop = end
                        dispatch(if (end == null) event("processing")
                            else event("listening").put("deviceId", deviceId()))
                    }
                }
                verify()
                val response = CompletableDeferred<PortalSpeech.Command>()
                if (canSpeak || followUp) answer = response
                dispatch(event("transcript").put("text", transcript.text).put("pipeline", transcript.pipeline)
                    .put("speak", canSpeak).put("deviceId", deviceId()))
                if (!canSpeak && !followUp) return
                val command = withTimeoutOrNull(90_000) { response.await() } ?: return
                if (command.text != null) {
                    verify()
                    withTimeout(90_000) {
                        audio.speak(session, transcript.pipeline, command.text) { verify() }
                    }
                    speaking = false
                }
                if (command.action != "follow_up") return
            }
        }
    }
}

internal interface PortalAudio {
    suspend fun listen(session: Session, pipeline: String?, verify: suspend () -> Unit,
        followUp: Boolean, onSpeech: () -> Unit, listening: ((() -> Unit)?) -> Unit): PortalSpeech.Transcript
    suspend fun speak(session: Session, pipeline: String?, text: String, verify: suspend () -> Unit)
    fun volume(percent: Int): Boolean
    fun stop()
}

private class DeviceAudio(private val activity: AppCompatActivity) : PortalAudio {
    private val speech = Speech()

    override suspend fun listen(session: Session, pipeline: String?, verify: suspend () -> Unit,
        followUp: Boolean, onSpeech: () -> Unit, listening: ((() -> Unit)?) -> Unit) = session.connected { wire ->
            PortalSpeech.recognize(wire, pipeline, verify, listening, followUp, onSpeech) { handler ->
                speech.record(activity, wire, handler)
            }
        }

    override suspend fun speak(session: Session, pipeline: String?, text: String, verify: suspend () -> Unit) {
        val audio = session.connected { PortalSpeech.synthesize(it, session.site, pipeline, text) }
        verify()
        val done = CompletableDeferred<Boolean>()
        speech.play(session, audio) { done.complete(it) }
        check(done.await())
    }

    override fun volume(percent: Int) = speech.volume(percent)
    override fun stop() = speech.stop()
}
