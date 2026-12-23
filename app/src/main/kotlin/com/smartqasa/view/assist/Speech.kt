package com.smartqasa.view.assist

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaDataSource
import android.media.MediaPlayer
import android.media.MediaRecorder
import com.smartqasa.view.connection.Session
import com.smartqasa.view.connection.ChannelIO
import com.smartqasa.view.connection.Wire
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import okhttp3.Request

internal class Speech {
    private var playback: MediaPlayer? = null
    private var cancelReply: (() -> Unit)? = null
    private var prepared = false
    private var gain: Float? = null

    // Main thread only. Keep changes made during synthesis, download and preparation
    // until this player is ready. Ordinary Assist uses a separate Speech instance.
    fun volume(percent: Int): Boolean {
        if (percent !in 0..100) return false
        val level = percent / 100f
        if (prepared) {
            try {
                playback?.setVolume(level, level)
            } catch (_: RuntimeException) {
                return false
            }
        }
        gain = level
        return true
    }

    suspend fun record(context: Context, wire: ChannelIO, handler: Int, ready: () -> Unit = {}) = withContext(Dispatchers.IO) {
        check(context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
        val mono = AudioFormat.CHANNEL_IN_MONO
        val pcm = AudioFormat.ENCODING_PCM_16BIT
        val size = AudioRecord.getMinBufferSize(16000, mono, pcm)
        check(size > 0)
        val mic = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, 16000, mono, pcm, maxOf(size, 6400))
        try {
            check(currentCoroutineContext().isActive)
            mic.startRecording()
            check(mic.recordingState == AudioRecord.RECORDSTATE_RECORDING)
            currentCoroutineContext().ensureActive()
            ready()
            val chunk = ByteArray(1280)
            while (currentCoroutineContext().isActive) {
                val n = mic.read(chunk, 0, chunk.size)
                check(n > 0)
                if (currentCoroutineContext().isActive) wire.binary(Pipeline.audio(handler, chunk.copyOf(n)))
            }
        } finally {
            runCatching { mic.stop() }
            mic.release()
        }
    }

    suspend fun play(session: Session, url: String, finished: (Boolean) -> Unit) {
        val bytes = withContext(Dispatchers.IO) {
            session.checkRoute()
            val request = Request.Builder().url(url).build()
            Wire.client.newCall(request).execute().use { response ->
                check(response.isSuccessful)
                val source = response.body.source()
                check(!source.request(8L * 1024 * 1024))
                source.readByteArray()
            }
        }
        session.checkRoute()
        play(bytes, finished)
    }

    /** Portal only. Start preparing on the first bytes; never fetch a second copy or replay. */
    suspend fun playReply(session: Session, url: String, started: () -> Unit, finished: (Boolean) -> Unit) =
        withContext(Dispatchers.Main.immediate) {
            val ok = try {
                coroutineScope {
                    session.checkRoute()
                    val target = checkNotNull(Pipeline.speechUrl(session.site, url))
                    val call = Wire.client.newCall(Request.Builder().url(target).build())
                    val source = ReplySource()
                    val played = CompletableDeferred<Boolean>()
                    val abort = { cancel(); source.close(); call.cancel() }
                    cancelReply = abort
                    try {
                        val received = async(Dispatchers.IO) {
                            try {
                                session.checkRoute()
                                call.execute().use { response ->
                                    check(response.isSuccessful)
                                    source.receive(response.body.byteStream(), response.body.contentLength())
                                }
                            } catch (error: Exception) {
                                source.close()
                                // Closing a cancelled OkHttp call also wakes read() with an IOException.
                                currentCoroutineContext().ensureActive()
                                throw error
                            }
                        }
                        source.ready.await()
                        session.checkRoute()
                        prepare(source, session::checkRoute, started) { played.complete(it) }
                        if (!played.await()) return@coroutineScope false
                        // A short/truncated response must never authorize another listening window.
                        received.await()
                        session.checkRoute()
                        true
                    } finally {
                        // Wake decoder reads before releasing the player, even on coroutine cancellation.
                        source.close()
                        call.cancel()
                        if (cancelReply === abort) {
                            cancelReply = null
                            stop()
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                false
            }
            currentCoroutineContext().ensureActive()
            finished(ok)
        }

    internal fun play(bytes: ByteArray, finished: (Boolean) -> Unit) {
        val source = object : MediaDataSource() {
            override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
                if (position < 0 || position >= bytes.size) return -1
                val n = minOf(size, bytes.size - position.toInt())
                bytes.copyInto(buffer, offset, position.toInt(), position.toInt() + n)
                return n
            }
            override fun getSize() = bytes.size.toLong()
            override fun close() = Unit
        }
        prepare(source, {}, {}) {
            stop()
            finished(it)
        }
    }

    private fun prepare(source: MediaDataSource, beforeStart: () -> Unit, started: () -> Unit, finished: (Boolean) -> Unit) {
        val player = MediaPlayer()
        playback = player
        fun finish(completed: Boolean) {
            if (playback !== player) return
            finished(completed)
        }
        player.apply {
            setDataSource(source)
            setOnPreparedListener {
                if (playback !== player || prepared) return@setOnPreparedListener
                try {
                    beforeStart()
                    gain?.let { level -> player.setVolume(level, level) }
                    prepared = true
                    player.start()
                    started()
                } catch (_: Exception) {
                    finish(false)
                }
            }
            setOnCompletionListener { finish(prepared) }
            setOnErrorListener { _, _, _ -> finish(false); true }
            prepareAsync()
        }
    }

    fun stop() {
        val abort = cancelReply
        cancelReply = null
        abort?.invoke()
        val player = playback
        playback = null
        prepared = false
        gain = null
        player?.release()
    }
}
