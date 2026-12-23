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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import okhttp3.Request

internal class Speech {
    private var playback: MediaPlayer? = null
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

    suspend fun record(context: Context, wire: ChannelIO, handler: Int) = withContext(Dispatchers.IO) {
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

    internal fun play(bytes: ByteArray, finished: (Boolean) -> Unit) {
        val player = MediaPlayer()
        playback = player
        fun finish(completed: Boolean) {
            if (playback !== player) return
            stop()
            finished(completed)
        }
        player.apply {
            setDataSource(object : MediaDataSource() {
                override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
                    if (position < 0 || position >= bytes.size) return -1
                    val n = minOf(size, bytes.size - position.toInt())
                    bytes.copyInto(buffer, offset, position.toInt(), position.toInt() + n)
                    return n
                }
                override fun getSize() = bytes.size.toLong()
                override fun close() = Unit
            })
            setOnPreparedListener {
                if (playback !== player) return@setOnPreparedListener
                try {
                    gain?.let { level -> player.setVolume(level, level) }
                    prepared = true
                    player.start()
                } catch (_: RuntimeException) {
                    finish(false)
                }
            }
            setOnCompletionListener { finish(true) }
            setOnErrorListener { _, _, _ -> finish(false); true }
            prepareAsync()
        }
    }

    fun stop() {
        val player = playback
        playback = null
        prepared = false
        gain = null
        player?.release()
    }
}
