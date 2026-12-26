package com.smartqasa.view

import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Looper
import com.smartqasa.view.assist.Speech
import com.smartqasa.view.kiosk.PortalAlarm
import java.util.concurrent.TimeUnit
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowMediaPlayer
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37])
class PortalReplyVolumeTest {
    private val context = RuntimeEnvironment.getApplication()
    private val reply = Speech()
    private val assist = Speech()
    private val timer = PortalAlarm(context)
    private val players = mutableListOf<MediaPlayer>()
    private val bytes = byteArrayOf(1, 2)
    private fun ready() = shadowOf(Looper.getMainLooper()).idleFor(100, TimeUnit.MILLISECONDS)

    @BeforeTest fun setup() {
        ShadowMediaPlayer.setCreateListener { player, _ ->
            // Robolectric starts at zero. Seed an audible level so a missed mute would fail.
            player.setVolume(.81f, .81f)
            players.add(player)
        }
        ShadowMediaPlayer.setMediaInfoProvider { ShadowMediaPlayer.MediaInfo(60_000, 50) }
    }

    @AfterTest fun cleanUp() {
        reply.stop()
        assist.stop()
        timer.stop()
        ShadowMediaPlayer.resetStaticState()
    }

    @Test fun changesDuringPreparationAndPlaybackAffectOnlyThisReply() {
        val audio = checkNotNull(context.getSystemService(AudioManager::class.java))
        fun streams() = listOf(AudioManager.STREAM_MUSIC, AudioManager.STREAM_ALARM,
            AudioManager.STREAM_NOTIFICATION).map { audio.getStreamVolume(it) to audio.isStreamMute(it) }
        val original = streams()
        assertTrue(timer.play("timer", "timer", 35))
        assist.play(bytes) {}
        assertTrue(reply.volume(70))
        reply.play(bytes) {}
        val (alarm, other, voice) = players
        assertFalse(voice.isPlaying)
        assertTrue(reply.volume(0))
        ready()
        assertTrue(voice.isPlaying)
        assertEquals(0f, shadowOf(voice).leftVolume)
        for (value in listOf(65, 0, 100)) {
            assertTrue(reply.volume(value))
            assertTrue(voice.isPlaying)
            assertEquals(value / 100f, shadowOf(voice).leftVolume)
            assertEquals(value / 100f, shadowOf(voice).rightVolume)
            assertTrue(alarm.isPlaying && other.isPlaying)
            assertEquals(.35f, shadowOf(alarm).leftVolume)
            assertEquals(.81f, shadowOf(other).leftVolume)
            assertEquals(original, streams())
        }
    }

    @Test fun onlyNormalPlayerCompletionCanAuthorizeFollowUpListening() {
        val outcomes = mutableListOf<Boolean>()
        reply.play(bytes) { outcomes += it }
        ready()
        val first = players.single()
        val stale = checkNotNull(shadowOf(first).onCompletionListener)
        shadowOf(first).invokeErrorListener(MediaPlayer.MEDIA_ERROR_UNKNOWN, 0)
        reply.play(bytes) { outcomes += it }
        stale.onCompletion(first)
        ready()
        assertEquals(listOf(false), outcomes)
        shadowOf(players.last()).invokeCompletionListener()
        assertEquals(listOf(false, true), outcomes)
    }

    @Test fun cancelledPreparationAndOldCallbacksCannotChangeTheNextPlayer() {
        var ended = 0
        reply.volume(0)
        reply.play(bytes) { ended++ }
        val old = players.single()
        val prepare = checkNotNull(shadowOf(old).onPreparedListener)
        val complete = checkNotNull(shadowOf(old).onCompletionListener)
        reply.stop()
        reply.volume(42)
        reply.play(bytes) { ended++ }
        val current = players.last()
        prepare.onPrepared(old)
        ready()
        complete.onCompletion(old)
        assertEquals(0, ended)
        assertTrue(current.isPlaying)
        assertEquals(.42f, shadowOf(current).leftVolume)
        shadowOf(current).invokeCompletionListener()
        assertEquals(1, ended)
        assertEquals(ShadowMediaPlayer.State.END, shadowOf(current).state)
    }
}
