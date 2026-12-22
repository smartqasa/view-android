package com.smartqasa.view

import android.app.NotificationManager
import android.content.DialogInterface
import android.media.AudioManager
import android.net.ConnectivityManager
import android.os.Build
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.SeekBar
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.view.descendants
import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.core.DisplayMode
import com.smartqasa.view.kiosk.AssistiveVolume
import com.smartqasa.view.kiosk.Levels
import com.smartqasa.view.kiosk.MusicVolumeSlider
import com.smartqasa.view.kiosk.Sound
import com.smartqasa.view.mobile.Outcome
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import org.robolectric.util.ReflectionHelpers
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31, 37])
class VolumeDialogTest {
    @Test fun opensWithoutWritingAndTracksAndroidLevels() = withSettings { audio, levels ->
        val page = settingsPage()
        val before = Sound.entries.associateWith(levels::read)
        val dialog = openVolume()
        val bars = dialog.bars()
        assertEquals(before, Sound.entries.associateWith(levels::read))
        assertEquals(before.filter { (sound, level) -> sound.adjustable && level != null }.keys, bars.keys)
        assertFalse(Sound.ASSISTANT in bars)
        assertFalse(Sound.ACCESSIBILITY in bars)
        assertEquals(Product.kiosk, checkNotNull(dialog.findViewById<View>(R.id.accessibilitySetup)).isShown)
        assertEquals(Product.kiosk, checkNotNull(dialog.findViewById<View>(R.id.volumeInfo)).isShown)
        val media = bars.getValue(Sound.MEDIA)
        val initial = checkNotNull(before[Sound.MEDIA])
        assertEquals(initial.minimum, media.min)
        assertEquals(initial.maximum, media.max)
        assertEquals(initial.current, media.progress)

        // Another stream changed at the same time. A single gesture must read both back.
        audio.setStreamVolume(AudioManager.STREAM_DTMF, 1, 0)
        val right = KeyEvent.KEYCODE_DPAD_RIGHT
        assertTrue(media.onKeyDown(right, KeyEvent(KeyEvent.ACTION_DOWN, right)))
        val updated = checkNotNull(levels.read(Sound.MEDIA))
        assertTrue(updated.current > initial.current)
        assertEquals(before[Sound.ALARM], levels.read(Sound.ALARM))
        checkNotNull(dialog.findViewById<ViewGroup>(R.id.channels)).let { rows ->
            val mediaRow = rows.getChildAt(0)
            assertEquals(updated.percent.toString(),
                mediaRow.findViewById<TextView>(R.id.channelPercent).text)
        }
        for ((sound, bar) in bars) assertEquals(levels.read(sound)?.current, bar.progress, sound.name)

        audio.setStreamVolume(AudioManager.STREAM_MUSIC, 2, 0)
        dialog.context.contentResolver.notifyChange(Settings.System.CONTENT_URI, null)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(2, media.progress)
        dialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(dialog.isShowing)
        assertTrue(page.isShowing)
        assertEquals(2, audio.getStreamVolume(AudioManager.STREAM_MUSIC))
    }

    @Test fun previewsRelativeDragsCommitsOnReleaseAndCancelsWithoutWriting() = withSettings { _, levels ->
        val dialog = openVolume()
        val media = dialog.bars().getValue(Sound.MEDIA) as MusicVolumeSlider
        val first = checkNotNull(dialog.findViewById<ViewGroup>(R.id.channels)).getChildAt(0)
        val left = first.findViewById<View>(R.id.channelStart)
        val right = first.findViewById<View>(R.id.channelIncrease)
        media.layout(0, 0, 400, 48)
        val start = media.progress
        val down = SystemClock.uptimeMillis()
        fun touch(action: Int, x: Float) {
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, 18f, 0)
            try { assertTrue(media.dispatchTouchEvent(event)) } finally { event.recycle() }
        }
        touch(MotionEvent.ACTION_DOWN, 200f)
        touch(MotionEvent.ACTION_MOVE, 280f)
        val expected = start + media.max / 5
        assertEquals(expected, media.displayedLevel)
        assertEquals(start, levels.read(Sound.MEDIA)?.current)
        touch(MotionEvent.ACTION_CANCEL, 280f)
        assertEquals(start, media.displayedLevel)
        assertEquals(start, levels.read(Sound.MEDIA)?.current)

        touch(MotionEvent.ACTION_DOWN, 200f)
        touch(MotionEvent.ACTION_MOVE, 280f)
        touch(MotionEvent.ACTION_UP, 280f)
        assertEquals(expected, levels.read(Sound.MEDIA)?.current)
        assertTrue(right.isShown)
        assertTrue(right.performClick())
        assertEquals(expected + 1, levels.read(Sound.MEDIA)?.current)
        assertTrue(left.performClick())
        assertEquals(expected, levels.read(Sound.MEDIA)?.current)
        shadowOf(Looper.getMainLooper()).idleFor(2, TimeUnit.SECONDS)
        assertFalse(right.isShown)
        assertFalse(media.editing)
        dialog.dismiss()
    }

    @Test fun speakerTogglesAndroidMuteWithoutChangingTheAlarm() = withSettings { _, levels ->
        val dialog = openVolume()
        val media = checkNotNull(dialog.findViewById<ViewGroup>(R.id.channels)).getChildAt(0)
        val speaker = media.findViewById<View>(R.id.channelStart)
        val alarm = levels.read(Sound.ALARM)
        assertTrue(speaker.isEnabled)
        assertEquals(false, levels.muted(Sound.MEDIA))
        assertTrue(speaker.performClick())
        assertEquals(true, levels.muted(Sound.MEDIA))
        assertEquals("Unmute Media", speaker.contentDescription)
        assertTrue(speaker.performClick())
        assertEquals(false, levels.muted(Sound.MEDIA))
        assertEquals(alarm, levels.read(Sound.ALARM))
        assertFalse(levels.mute(Sound.ASSISTANT, true))
        dialog.dismiss()
    }

    @Test fun nativeStepsCanExceedOneHundredButPercentagesCannot() = withSettings { audio, levels ->
        shadowOf(audio).setStreamMaxVolume(150)
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, 110, 0)
        val dialog = openVolume()
        val bar = dialog.bars().getValue(Sound.MEDIA)
        assertEquals(150, bar.max)
        assertEquals(110, bar.progress)
        val right = KeyEvent.KEYCODE_DPAD_RIGHT
        assertTrue(bar.onKeyDown(right, KeyEvent(KeyEvent.ACTION_DOWN, right)))
        assertTrue(bar.progress > 110)
        assertEquals(Outcome.DENIED, levels.apply(Sound.MEDIA, 120))
        assertEquals(bar.progress, levels.read(Sound.MEDIA)?.current)
        dialog.dismiss()
    }

    @Test fun showsSpeechWhenActiveAndRespectsDoNotDisturb() = withSettings { _, levels ->
        val policy = RuntimeEnvironment.getApplication().getSystemService(NotificationManager::class.java)
        shadowOf(policy).setNotificationPolicyAccessGranted(true)
        policy.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_PRIORITY)
        ReflectionHelpers.setStaticField(AssistiveVolume::class.java, "active", true)
        try {
            val dialog = openVolume()
            val bars = dialog.bars()
            assertFalse(checkNotNull(dialog.findViewById<View>(R.id.accessibilitySetup)).isShown)
            assertEquals(levels.read(Sound.ACCESSIBILITY) != null, Sound.ACCESSIBILITY in bars)
            assertTrue(bars.getValue(Sound.MEDIA).isEnabled)
            assertFalse(bars.getValue(Sound.RING).isEnabled)
            assertFalse(bars.getValue(Sound.NOTIFICATION).isEnabled)
            assertFalse(bars.getValue(Sound.SYSTEM).isEnabled)
            dialog.dismiss()
        } finally {
            ReflectionHelpers.setStaticField(AssistiveVolume::class.java, "active", false)
        }
    }

    private fun openVolume(): AlertDialog {
        chooseSetting(if (Product.kiosk) R.id.volumeAdjustments else R.id.deviceControls)
        return ShadowDialog.getLatestDialog() as AlertDialog
    }

    private fun AlertDialog.bars() = checkNotNull(findViewById<ViewGroup>(R.id.channels))
        .descendants.filterIsInstance<SeekBar>().associateBy { bar ->
            Sound.entries.single { context.getString(it.label) == bar.contentDescription }
        }

    private fun withSettings(check: (AudioManager, Levels) -> Unit) {
        val app = RuntimeEnvironment.getApplication()
        if (Build.VERSION.SDK_INT < 33) {
            shadowOf(app).grantPermissions(app.packageName + ".DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
        }
        shadowOf(app.getSystemService(ConnectivityManager::class.java)).setActiveNetworkInfo(null)
        val audio = app.getSystemService(AudioManager::class.java)
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, 3, 0)
        val site = checkNotNull(Dashboard.forSetup("https://home.example.org"))
        SettingsStore(app).save(Configuration(site, DisplayMode(kiosk = Product.kiosk, brightness = 70),
            credential = "fixture", installId = "fixture"))
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val activity = controller.get()
            if (Product.kiosk) activity.unlockSettings() else activity.openPhoneDrawer()
            chooseSetting(R.id.openSettings)
            if (Product.kiosk) chooseSetting(R.id.deviceControls)
            check(audio, Levels(app))
        } finally {
            controller.pause().stop().destroy()
        }
    }
}
