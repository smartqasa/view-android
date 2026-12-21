package com.smartqasa.view.assist

import android.Manifest
import android.content.pm.PackageManager
import android.view.inputmethod.EditorInfo
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.smartqasa.view.R
import com.smartqasa.view.connection.Session
import com.smartqasa.view.connection.ChannelIO
import com.smartqasa.view.databinding.AssistBinding
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.json.JSONObject

/** One foreground conversation. Recording only starts after a tap, permission and an STT-ready event. */
internal class Assist(private val activity: AppCompatActivity) {
    private var dialog: AlertDialog? = null
    private lateinit var ui: AssistBinding
    private var session: Session? = null
    private var task: Job? = null
    private var mic: Job? = null
    private var stop: (() -> Unit)? = null
    private var conversation: String? = null
    private var pipelineId: String? = null
    private val speech = Speech()
    private var waiting = false
    private val permission = activity.registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (!waiting || dialog?.isShowing != true) return@registerForActivityResult
        waiting = false
        if (ok) ask(null) else ui.status.setText(R.string.audio_denied)
    }

    fun show(connection: Session, pipeline: String? = null) {
        if (dialog != null) return
        session = connection
        pipelineId = pipeline
        ui = AssistBinding.inflate(activity.layoutInflater)
        dialog = MaterialAlertDialogBuilder(activity).setTitle(R.string.assist)
            .setView(ui.root).setNegativeButton(R.string.close, null)
            .setOnDismissListener { close() }.show()
        ui.send.setOnClickListener {
            val text = ui.question.text.toString().trim()
            if (text.isNotEmpty()) {
                ui.question.text.clear()
                ask(text)
            }
        }
        ui.question.setOnEditorActionListener { _, action, _ ->
            action == EditorInfo.IME_ACTION_SEND && ui.send.isEnabled && ui.send.performClick()
        }
        ui.talk.setOnClickListener {
            when {
                stop != null -> stop?.invoke()
                activity.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED -> ask(null)
                else -> {
                    waiting = true
                    permission.launch(Manifest.permission.RECORD_AUDIO)
                }
            }
        }
        ui.cancelRun.setOnClickListener { cancel() }
    }

    private fun line(label: Int, words: String) {
        val previous = if (ui.transcript.text == activity.getText(R.string.assist_intro)) "" else ui.transcript.text
        val transcript = listOf(previous, activity.getString(label, words))
            .filter { it.isNotBlank() }.joinToString("\n\n")
        ui.transcript.text = transcript.takeLast(3000)
    }

    private fun controls(busy: Boolean, status: Int? = null) {
        ui.send.isEnabled = !busy
        ui.question.isEnabled = !busy
        ui.cancelRun.isVisible = busy
        ui.talk.isEnabled = !busy || stop != null
        ui.talk.setText(if (stop == null) R.string.talk else R.string.stop)
        ui.status.text = status?.let(activity::getText) ?: ""
    }

    private fun ask(question: String?) {
        val active = session ?: return
        if (task != null) return
        if (question != null) line(R.string.you_asked, question)
        controls(true, R.string.processing)
        task = activity.lifecycleScope.launch {
            try {
                val reply = withTimeout(75_000) {
                    active.connected { wire -> run(wire, question, active.site) }
                }
                task = null
                if (reply != null) {
                    controls(true, R.string.speaking)
                    task = activity.lifecycleScope.launch {
                        try {
                            speech.play(active, reply) { if (session === active) cancel() }
                        } catch (_: Exception) {
                            if (session === active) cancel(R.string.voice_missing)
                        }
                    }
                } else controls(false)
            } catch (e: Exception) {
                if (e is CancellationException && e !is TimeoutCancellationException) return@launch
                cancel(if (question == null) R.string.voice_missing else R.string.assist_failed)
            }
        }
    }

    internal suspend fun run(
        wire: ChannelIO, question: String?, site: com.smartqasa.view.core.Dashboard,
        capture: suspend (ChannelIO, Int) -> Unit = { transport, id -> speech.record(activity, transport, id) },
    ): String? = coroutineScope {
        val voice = question == null
        var speak = false
        if (voice) {
            wire.send(JSONObject().put("id", 1).put("type", "assist_pipeline/pipeline/list"))
            val list = wire.read()
            speak = list.optJSONObject("result")?.let { Pipeline.canSpeak(it, pipelineId) } == true
        }
        wire.send(Pipeline.start(question, conversation, speak, pipelineId))
        var handler = -1
        var audio: String? = null
        var answered = false
        var timer: Job? = null
        while (true) {
            val packet = wire.read()
            if (packet.optInt("id") != 2) continue
            if (packet.optString("type") == "result") {
                check(packet.optBoolean("success"))
                continue
            }
            val event = packet.getJSONObject("event")
            val data = event.optJSONObject("data") ?: JSONObject()
            when (event.getString("type")) {
                "run-start" -> {
                    handler = data.optJSONObject("runner_data")?.optInt("stt_binary_handler_id", -1) ?: -1
                    if (!data.isNull("conversation_id")) conversation = data.getString("conversation_id")
                }
                "stt-start" -> {
                    check(voice && handler in 0..255 && mic == null)
                    mic = launch { capture(wire, handler) }
                    stop = {
                        mic?.cancel()
                        timer?.cancel()
                        stop = null
                        controls(true, R.string.processing)
                        runCatching { wire.binary(Pipeline.audio(handler)) }.onFailure { wire.close() }
                    }
                    controls(true, R.string.listening)
                    timer = launch { delay(30_000); stop?.invoke() }
                }
                "stt-vad-end" -> stop?.invoke()
                "stt-end" -> {
                    timer?.cancel()
                    mic?.cancel()
                    stop = null
                    controls(true, R.string.processing)
                    val words = data.getJSONObject("stt_output").optString("text")
                    if (words.isNotBlank()) line(R.string.you_asked, words)
                }
                "intent-end" -> {
                    val result = data.getJSONObject("intent_output")
                    if (!result.isNull("conversation_id")) conversation = result.getString("conversation_id")
                    Pipeline.reply(result)?.let { line(R.string.assist_says, it); answered = true }
                }
                "tts-end" -> if (voice) {
                    val path = data.getJSONObject("tts_output").optString("url")
                    audio = Pipeline.speechUrl(site, path)
                }
                "error" -> error("Assist unavailable")
                "run-end" -> break
            }
        }
        timer?.cancel()
        mic?.cancel()
        mic = null
        stop = null
        check(answered || audio != null)
        audio
    }

    fun pause() {
        if (task != null) cancel()
    }

    private fun cancel(reason: Int? = null) {
        task?.cancel()
        task = null
        mic?.cancel()
        mic = null
        stop = null
        speech.stop()
        if (dialog != null) controls(false, reason)
    }

    fun close() {
        val previous = dialog
        dialog = null
        previous?.setOnDismissListener(null)
        previous?.dismiss()
        waiting = false
        session = null
        pipelineId = null
        conversation = null
        cancel()
    }
}
