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

/** One trusted dock click authorizes one foreground utterance and at most one spoken response. */
internal class PortalVoice(
    private val activity: AppCompatActivity,
    private val audio: PortalAudio = DeviceAudio(activity),
    private val assistDevice: (Session) -> String? = Delivery::assistDevice,
) {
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
        val next = Turn(action.id, page, session, current, reply, dispatch)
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
        val id: String, val page: WebView, private val session: Session, private val current: () -> Boolean,
        private val reply: (Boolean) -> Unit, private val dispatch: (JSONObject) -> Unit,
    ) {
        val url = page.url
        val job = activity.lifecycleScope.launch(start = CoroutineStart.LAZY) { run() }
        var askingPermission = false
        private var accepted = false
        private var stop: (() -> Unit)? = null
        private var answer: CompletableDeferred<String>? = null

        fun visible() = turn === this && current() && url == page.url && DashPower.onDash(session.site, url)

        fun handle(action: PortalSpeech.Command) = when (action.action) {
            "stop" -> stop?.invoke() != null
            "speak" -> {
                val pending = answer
                pending != null && !pending.isCompleted && action.text != null &&
                    audio.volume(action.volume ?: 100) && pending.complete(action.text)
            }
            "volume" -> answer?.isCompleted == true && action.volume != null && audio.volume(action.volume)
            else -> false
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
                " && window.__viewPortalVoiceCheck?.(" + JSONObject.quote(id) + ",$start)"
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
                        converse()
                    } finally {
                        guard.cancel()
                    }
                }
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
            // Recheck the authenticated subscription at each handoff. Never cache the area.
            fun deviceId() = if (options.area) assistDevice(session) else null
            val transcript = withTimeout(75_000) {
                audio.listen(session, options.pipeline?.id, { verify() }) { end ->
                    stop = end
                    dispatch(if (end == null) event("processing") else event("listening").put("deviceId", deviceId()))
                }
            }
            verify()
            val response = CompletableDeferred<String>()
            if (options.speak) answer = response
            dispatch(event("transcript").put("text", transcript.text).put("pipeline", transcript.pipeline)
                .put("speak", options.speak).put("deviceId", deviceId()))
            if (!options.speak) return
            val words = withTimeoutOrNull(90_000) { response.await() } ?: return
            verify()
            withTimeout(90_000) {
                audio.speak(session, transcript.pipeline, words) { verify() }
            }
        }
    }
}

internal interface PortalAudio {
    suspend fun listen(session: Session, pipeline: String?, verify: suspend () -> Unit,
        listening: ((() -> Unit)?) -> Unit): PortalSpeech.Transcript
    suspend fun speak(session: Session, pipeline: String?, text: String, verify: suspend () -> Unit)
    fun volume(percent: Int): Boolean
    fun stop()
}

private class DeviceAudio(private val activity: AppCompatActivity) : PortalAudio {
    private val speech = Speech()

    override suspend fun listen(session: Session, pipeline: String?, verify: suspend () -> Unit,
        listening: ((() -> Unit)?) -> Unit) = session.connected { wire ->
            PortalSpeech.recognize(wire, pipeline, verify, listening) { handler ->
                speech.record(activity, wire, handler)
            }
        }

    override suspend fun speak(session: Session, pipeline: String?, text: String, verify: suspend () -> Unit) {
        val audio = session.connected { PortalSpeech.synthesize(it, session.site, pipeline, text) }
        verify()
        val done = CompletableDeferred<Unit>()
        speech.play(session, audio) { done.complete(Unit) }
        done.await()
    }

    override fun volume(percent: Int) = speech.volume(percent)
    override fun stop() = speech.stop()
}
