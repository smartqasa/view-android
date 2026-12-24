package com.smartqasa.view.browser

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import com.smartqasa.view.R

/** One local notification at the device's current level, independent of camera audio. */
internal class CameraChime(private val context: Context) {
    private var player: MediaPlayer? = null

    fun play(): Boolean {
        stop()
        return try {
            val sound = MediaPlayer()
            player = sound
            sound.setOnCompletionListener { if (player === it) stop() }
            sound.setOnErrorListener { failed, _, _ ->
                if (player === failed) stop()
                true
            }
            sound.setAudioAttributes(AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_NOTIFICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build())
            context.resources.openRawResourceFd(R.raw.portal_camera_chime).use {
                sound.setDataSource(checkNotNull(it))
            }
            sound.prepare()
            sound.start()
            true
        } catch (_: Exception) {
            stop()
            false
        }
    }

    fun stop() {
        val active = player ?: return
        player = null
        runCatching { active.release() }
    }
}
