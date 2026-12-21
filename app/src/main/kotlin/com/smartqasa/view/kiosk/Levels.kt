package com.smartqasa.view.kiosk

import android.accessibilityservice.AccessibilityService
import android.app.NotificationManager
import android.content.Context
import android.media.AudioManager
import android.os.Build
import android.view.accessibility.AccessibilityEvent
import com.smartqasa.view.R
import com.smartqasa.view.mobile.Outcome
import kotlin.math.roundToInt

/** Audio routing only. No events, content, gestures, input filtering or UI automation. */
class AssistiveVolume : AccessibilityService() {
    override fun onServiceConnected() { active = true }
    override fun onDestroy() { active = false; super.onDestroy() }
    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit
    override fun onInterrupt() = Unit

    companion object {
        @Volatile var active = false
            private set
    }
}

internal enum class Sound(val label: Int, val stream: Int) {
    MEDIA(R.string.volume_media, AudioManager.STREAM_MUSIC),
    RING(R.string.volume_ring, AudioManager.STREAM_RING),
    NOTIFICATION(R.string.volume_notification, AudioManager.STREAM_NOTIFICATION),
    ALARM(R.string.volume_alarm, AudioManager.STREAM_ALARM),
    CALL(R.string.volume_call, AudioManager.STREAM_VOICE_CALL),
    SYSTEM(R.string.volume_system, AudioManager.STREAM_SYSTEM),
    DTMF(R.string.volume_dtmf, AudioManager.STREAM_DTMF),
    ACCESSIBILITY(R.string.volume_access, AudioManager.STREAM_ACCESSIBILITY),
    ASSISTANT(R.string.volume_assistant, if (Build.VERSION.SDK_INT >= 37) AudioManager.STREAM_ASSISTANT else -1);

    val supported get() = stream >= 0 && (this != ACCESSIBILITY || AssistiveVolume.active)
    // Android allows an ordinary app to read this stream but reserves writes for audio routing.
    val adjustable get() = this != ASSISTANT
}

internal data class Level(val minimum: Int, val maximum: Int, val current: Int) {
    init { require(minimum >= 0 && maximum > minimum && current in minimum..maximum) }
    val percent get() = (100.0 * current / maximum).roundToInt()
    fun index(value: Int): Int {
        require(value in 0..100)
        return (maximum * (value / 100.0)).roundToInt().coerceIn(minimum, maximum)
    }
}

internal class Levels(context: Context) {
    private val audio = context.getSystemService(AudioManager::class.java)
    private val policy = context.getSystemService(NotificationManager::class.java)

    fun restricted(sound: Sound) = when (sound) {
        Sound.RING, Sound.NOTIFICATION, Sound.SYSTEM ->
            policy.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL
        else -> false
    }

    fun read(sound: Sound): Level? = runCatching {
        if (!sound.supported || audio.isVolumeFixed) return null
        val stream = sound.stream
        Level(if (Build.VERSION.SDK_INT >= 28) audio.getStreamMinVolume(stream) else 0,
            audio.getStreamMaxVolume(stream), audio.getStreamVolume(stream))
    }.getOrNull()

    fun muted(sound: Sound): Boolean? = runCatching {
        if (!sound.supported || !sound.adjustable || sound == Sound.CALL) return null
        audio.isStreamMute(sound.stream)
    }.getOrNull()

    fun mute(sound: Sound, muted: Boolean): Boolean = runCatching {
        if (restricted(sound) || read(sound) == null || this.muted(sound) == null) return false
        val action = if (muted) AudioManager.ADJUST_MUTE else AudioManager.ADJUST_UNMUTE
        audio.adjustStreamVolume(sound.stream, action, 0)
        this.muted(sound) == muted
    }.getOrDefault(false)

    fun apply(sound: Sound, value: Int, steps: Boolean = false): Outcome {
        if (value < 0 || (!steps && value > 100)) return Outcome.DENIED
        if (!sound.adjustable) return Outcome.UNSUPPORTED
        val range = read(sound) ?: return Outcome.UNSUPPORTED
        val target = if (steps) value.coerceIn(range.minimum, range.maximum) else range.index(value)
        return try {
            // Never request notification-policy access or change the ringer mode directly.
            if (restricted(sound)) return Outcome.DENIED
            if (range.current != target) audio.setStreamVolume(sound.stream, target, 0)
            if (read(sound)?.current == target) Outcome.APPLIED else Outcome.DENIED
        } catch (_: SecurityException) { Outcome.DENIED }
        catch (_: RuntimeException) { Outcome.FAILED }
    }
}
