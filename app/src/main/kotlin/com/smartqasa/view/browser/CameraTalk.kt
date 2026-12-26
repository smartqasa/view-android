package com.smartqasa.view.browser

import android.Manifest
import android.app.ActivityManager
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.SystemClock
import android.util.Base64
import android.webkit.WebView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.smartqasa.view.Product
import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.mobile.CameraPopup
import kotlin.coroutines.resume
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject

/** A microphone session for one local Talk tap. Never grant microphone access to the WebView. */
internal class CameraTalk(
    private val activity: AppCompatActivity,
    private val record: suspend (suspend (String) -> Unit) -> Unit = { send -> microphone(activity, send) },
) {
    data class Command(val id: String, val camera: String, val token: String, val start: Boolean,
        val touch: Boolean = false) {
        fun message() = JSONObject().put("token", token)
        fun proof() = message().put("camera", camera).put("id", id)
    }

    private var popup: CameraPopup? = null
    private var expires = 0L
    private var call: Call? = null
    private var pending: CompletableDeferred<Boolean>? = null
    private val permission = activity.registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        val result = pending
        pending = null
        result?.complete(it)
    }

    fun displayed(request: CameraPopup) {
        if (popup?.camera != request.camera || expired()) close()
        popup = request
        expires = SystemClock.elapsedRealtime() + request.duration * 1000L
    }

    private fun expired() = SystemClock.elapsedRealtime() >= expires

    fun request(command: Command, view: WebView, home: Dashboard, current: () -> Boolean, send: (JSONObject) -> Unit) {
        if (command.touch) return touch(command, view, home, current)
        if (!command.start) {
            if (call?.command == command.copy(start = true)) call?.end()
            return
        }
        if (!Product.kiosk || call != null || pending != null || popup?.id != command.id ||
            popup?.camera != command.camera || expired() || !current()) return send(command.message())
        val next = Call(command, view, home, current, send)
        call = next
        next.job.start()
    }

    // A message alone can never extend the microphone session. Require a single-use
    // proof from the same active document, then restart only the original duration.
    private fun touch(command: Command, view: WebView, home: Dashboard, current: () -> Boolean) {
        val request = popup ?: return
        val url = view.url
        fun eligible() = Product.kiosk && popup === request && !expired() && current() &&
            url == view.url && PortalPower.onPortal(home, url)
        if (request.id != command.id || request.camera != command.camera || !eligible()) return
        val at = SystemClock.elapsedRealtime()
        val script = "location.origin === " + JSONObject.quote(home.origin) +
            " && window.__viewPortalCameraTouch?.(" + command.proof() + ")"
        runCatching {
            view.evaluateJavascript(script) { result ->
                if (result == "true" && SystemClock.elapsedRealtime() - at <= 1_000L && eligible())
                    expires = maxOf(expires, at + request.duration * 1000L)
            }
        }
    }

    fun pause() {
        // The Android permission prompt interrupts focus before any recording begins.
        if (call?.asking != true) call?.end()
    }

    fun close() {
        popup = null
        call?.end()
    }

    private inner class Call(
        val command: Command, val view: WebView, val home: Dashboard, val current: () -> Boolean,
        val send: (JSONObject) -> Unit,
    ) {
        private val url = view.url
        var asking = false
        val job: Job = activity.lifecycleScope.launch(start = CoroutineStart.LAZY) {
            try {
                verify(true)
                if (!permitted()) {
                    // A locked task cannot open an arbitrary permission UI. Only View's
                    // PIN-protected Permissions drawer can authorize that system activity.
                    check(activity.getSystemService(ActivityManager::class.java).lockTaskModeState ==
                        ActivityManager.LOCK_TASK_MODE_NONE)
                    asking = true
                    val result = CompletableDeferred<Boolean>()
                    pending = result
                    try {
                        permission.launch(Manifest.permission.RECORD_AUDIO)
                    } catch (error: RuntimeException) {
                        pending = null
                        throw error
                    }
                    check(withTimeout(60_000) { result.await() })
                    withTimeout(2_000) { while (!visible()) delay(50) }
                    asking = false
                    verify(false)
                }
                check(permitted())
                coroutineScope {
                    val guard = launch { while (true) { delay(300); verify(false) } }
                    try {
                        record { pcm ->
                            check(permitted() && visible())
                            send(command.message().put("pcm", pcm))
                        }
                    } finally { guard.cancel() }
                }
            } catch (_: Exception) {
                // Permission loss, navigation and renderer timeouts all end this call. Never retry.
            } finally { finish() }
        }

        private fun permitted() = activity.checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

        private fun visible() = call === this && !expired() && popup?.camera == command.camera &&
            view.url == url && PortalPower.onPortal(home, url) && current()

        private suspend fun verify(start: Boolean) {
            check(visible())
            val script = "location.origin === " + JSONObject.quote(home.origin) +
                " && window.__viewPortalCameraCheck?.(" + command.proof() + ",$start)"
            val confirmed = withTimeout(1_000) {
                suspendCancellableCoroutine { result ->
                    view.evaluateJavascript(script) { if (result.isActive) result.resume(it == "true") }
                }
            }
            check(confirmed && visible())
        }

        fun end() { finish(); job.cancel() }

        private fun finish() {
            if (call !== this) return
            call = null
            send(command.message())
        }
    }

    companion object {
        private val hex = Regex("[0-9a-f]{32}")
        fun parse(value: JSONObject): Command? {
            if (!Product.kiosk || value.length() != 4) return null
            val id = value.opt("id") as? String ?: return null
            val token = value.opt("token") as? String ?: return null
            val camera = value.opt("camera") as? String ?: return null
            if (!hex.matches(token) || !hex.matches(id) || !CameraPopup.validCamera(camera))
                return null
            return when (value.opt("action")) {
                "start", "stop" -> Command(id, camera, token, value.opt("action") == "start")
                "touch" -> Command(id, camera, token, start = false, touch = true)
                else -> null
            }
        }

        private suspend fun microphone(activity: AppCompatActivity, send: suspend (String) -> Unit) =
            withContext(Dispatchers.IO) {
                check(activity.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
                val mono = AudioFormat.CHANNEL_IN_MONO
                val pcm = AudioFormat.ENCODING_PCM_16BIT
                val size = AudioRecord.getMinBufferSize(16_000, mono, pcm)
                check(size > 0)
                val mic = AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION, 16_000, mono, pcm,
                    maxOf(size, 6400))
                try {
                    currentCoroutineContext().ensureActive()
                    mic.startRecording()
                    check(mic.recordingState == AudioRecord.RECORDSTATE_RECORDING)
                    val chunk = ByteArray(1280) // 40 ms, signed little-endian mono.
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = mic.read(chunk, 0, chunk.size)
                        check(n > 0 && n % 2 == 0)
                        val encoded = Base64.encodeToString(chunk, 0, n, Base64.NO_WRAP)
                        withContext(Dispatchers.Main.immediate) { send(encoded) }
                    }
                } finally {
                    runCatching { mic.stop() }
                    mic.release()
                }
            }
    }
}
