package com.smartqasa.view

import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Looper
import com.smartqasa.view.kiosk.PortalAlarm
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowMediaPlayer
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37])
class PortalAlarmTest {
    private val context = RuntimeEnvironment.getApplication()
    private val alarm = PortalAlarm(context)
    private val players = mutableListOf<MediaPlayer>()

    @BeforeTest fun setup() {
        ShadowMediaPlayer.setCreateListener { player, _ -> players.add(player) }
        ShadowMediaPlayer.setMediaInfoProvider { ShadowMediaPlayer.MediaInfo(60_000, 0) }
    }

    @AfterTest fun cleanUp() {
        alarm.stop()
        ShadowMediaPlayer.resetStaticState()
    }

    @Test fun alarmUsesLocalGainAndRenewalKeepsTheSamePlayerUntilExpiry() {
        val audio = checkNotNull(context.getSystemService(AudioManager::class.java))
        val streams = listOf(AudioManager.STREAM_ALARM, AudioManager.STREAM_MUSIC)
        val original = streams.map { audio.getStreamVolume(it) to audio.isStreamMute(it) }
        assertTrue(alarm.play("first", "alarm", 25))
        val player = players.single()
        val playback = shadowOf(player)
        assertTrue(player.isPlaying && player.isLooping)
        assertEquals(AudioAttributes.USAGE_ALARM, playback.audioAttributes.usage)
        assertEquals(AudioAttributes.CONTENT_TYPE_SONIFICATION, playback.audioAttributes.contentType)
        assertEquals(0.25f, playback.leftVolume)
        val loop = shadowOf(Looper.getMainLooper())
        for (volume in listOf(0, 100, 60, 60)) {
            loop.idleFor(5, TimeUnit.SECONDS)
            assertTrue(alarm.play("first", "alarm", volume))
            assertEquals(player, players.single())
            assertEquals(volume / 100f, playback.rightVolume)
        }
        assertEquals(original, streams.map { audio.getStreamVolume(it) to audio.isStreamMute(it) })
        loop.idleFor(14_999, TimeUnit.MILLISECONDS)
        assertTrue(player.isPlaying)
        loop.idleFor(1, TimeUnit.MILLISECONDS)
        assertEquals(ShadowMediaPlayer.State.END, playback.state)
    }

    @Test fun replacingAndStoppingOnlyAffectTheMatchingChime() {
        assertTrue(alarm.play("first", "timer", 50))
        val old = players.single()
        val callback = checkNotNull(shadowOf(old).onCompletionListener)
        assertTrue(alarm.play("first", "alarm", 50))
        assertEquals(ShadowMediaPlayer.State.END, shadowOf(old).state)
        assertTrue(alarm.play("second", "alarm", 50))
        assertEquals(ShadowMediaPlayer.State.END, shadowOf(players[1]).state)
        val latest = players.last()
        callback.onCompletion(old)
        alarm.stop("first")
        assertTrue(latest.isPlaying)
        alarm.stop("second")
        assertEquals(ShadowMediaPlayer.State.END, shadowOf(latest).state)
        alarm.stop()
    }

    @Test fun badRequestsAndPlayerErrorsDoNotLeaveOrphanedPlayback() {
        assertFalse(alarm.play("", "timer", 20))
        assertFalse(alarm.play("first", "unknown", 20))
        assertFalse(alarm.play("first", "timer", -1))
        assertFalse(alarm.play("first", "timer", 101))
        assertTrue(players.isEmpty())
        assertTrue(alarm.play("first", "timer", 50))
        val player = players.single()
        shadowOf(player).invokeErrorListener(MediaPlayer.MEDIA_ERROR_UNKNOWN, 0)
        assertEquals(ShadowMediaPlayer.State.END, shadowOf(player).state)
        ShadowMediaPlayer.setMediaInfoProvider { throw IllegalStateException("Unavailable decoder") }
        assertFalse(alarm.play("second", "alarm", 50))
        assertEquals(ShadowMediaPlayer.State.END, shadowOf(players.last()).state)
    }
}
