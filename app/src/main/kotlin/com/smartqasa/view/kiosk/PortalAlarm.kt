package com.smartqasa.view.kiosk

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import com.smartqasa.view.R

/** One local chime, renewed by the visible Portal clock every five seconds. Main thread only. */
internal class PortalAlarm(context: Context) : PortalClock {
    private class Playback(val token: String, val kind: String, val player: MediaPlayer)

    private val resources = context.applicationContext.resources
    private val main = Handler(Looper.getMainLooper())
    private val expire = Runnable { stop() }
    private var active: Playback? = null

    override fun play(token: String, kind: String, volume: Int): Boolean {
        if (token.isBlank() || volume !in 0..100) return false
        val sound = when (kind) {
            "timer" -> R.raw.portal_timer_expire
            "alarm" -> R.raw.portal_alarm_expire
            else -> return false
        }
        val current = active?.takeIf { it.token == token && it.kind == kind }
        if (current == null) stop()
        return try {
            val player = current?.player ?: prepare(token, kind, sound)
            // Android's alarm stream and interruption policy remain authoritative.
            val gain = volume / 100f
            player.setVolume(gain, gain)
            if (current == null) player.start()
            main.removeCallbacks(expire)
            if (active?.player !== player || !main.postDelayed(expire, 15_000L)) {
                stop()
                false
            } else true
        } catch (_: Exception) {
            stop()
            false
        }
    }

    private fun prepare(token: String, kind: String, sound: Int): MediaPlayer {
        val player = MediaPlayer()
        active = Playback(token, kind, player)
        player.setOnErrorListener { failed, _, _ ->
            if (active?.player === failed) stop()
            true
        }
        player.setOnCompletionListener { ended ->
            if (active?.player === ended) stop()
        }
        player.setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ALARM)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
        )
        resources.openRawResourceFd(sound).use { player.setDataSource(checkNotNull(it)) }
        player.prepare()
        player.isLooping = true
        return player
    }

    override fun stop(token: String?) {
        val current = active ?: return
        if (token != null && token != current.token) return
        active = null
        main.removeCallbacks(expire)
        runCatching { current.player.release() }
    }
}
