package com.smartqasa.view.kiosk

import android.content.Intent
import android.database.ContentObserver
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.WindowManager
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.smartqasa.view.R
import com.smartqasa.view.databinding.VolumeChannelBinding
import com.smartqasa.view.databinding.VolumePanelBinding
import com.smartqasa.view.databinding.VolumeSliderBinding
import com.smartqasa.view.mobile.Outcome
import java.text.NumberFormat

/** One local editor. Levels belong to Android and can change together on the same output. */
internal fun AppCompatActivity.showVolumeAdjustments(levels: Levels, protection: Protection, kiosk: Boolean) {
    val panel = VolumePanelBinding.inflate(layoutInflater)
    val numbers = NumberFormat.getIntegerInstance(resources.configuration.locales[0])
    val dialog = MaterialAlertDialogBuilder(this)
        .setBackground(GradientDrawable().apply {
            cornerRadius = 28f * resources.displayMetrics.density
            setColor(getColor(R.color.panel))
        })
        .setTitle(if (kiosk) R.string.volume_adjustments else R.string.sound_only)
        .setView(panel.root)
        .setPositiveButton(R.string.volume_done, null)
        .create()
    val channels = linkedMapOf<Sound, VolumeChannelBinding>()

    val noMute = mutableSetOf<Sound>()

    fun VolumeSliderBinding.updateButtons(sound: Sound) {
        val slider = channelLevel
        val label = getString(sound.label)
        val editing = slider.editing
        channelPercent.isVisible = !editing
        channelIncrease.isVisible = editing
        channelIncrease.isEnabled = slider.isEnabled && slider.displayedLevel < slider.max
        channelIncrease.alpha = if (channelIncrease.isEnabled) 1f else 0.4f
        if (editing) {
            channelStart.setImageResource(R.drawable.ic_volume_minus)
            channelStart.contentDescription = getString(R.string.volume_decrease, label)
            channelStart.isEnabled = slider.isEnabled && slider.displayedLevel > slider.min
        } else {
            val muted = levels.muted(sound)
            channelStart.setImageResource(if (muted == true) R.drawable.ic_volume_muted else R.drawable.ic_volume_speaker)
            channelStart.contentDescription = getString(if (muted == true) R.string.volume_unmute else R.string.volume_mute, label)
            channelStart.isEnabled = slider.isEnabled && muted != null && sound !in noMute
        }
        channelStart.alpha = if (channelStart.isEnabled) 1f else 0.4f
    }

    fun refresh() {
        var limited = false
        var count = 0
        for ((sound, row) in channels) {
            val level = levels.read(sound)
            row.root.isVisible = level != null
            if (level == null) continue
            count++
            val slider = row.volumeSlider.channelLevel
            slider.isEnabled = !levels.restricted(sound)
            if (!slider.isEnabled) limited = true
            row.root.alpha = if (slider.isEnabled) 1f else 0.55f
            // Use real stream steps, including the minimum for voice calls.
            slider.max = level.maximum
            slider.min = level.minimum
            slider.progress = level.current
            val value = getString(R.string.percent, level.percent)
            row.volumeSlider.channelPercent.text = numbers.format(level.percent)
            row.volumeSlider.updateButtons(sound)
            ViewCompat.setStateDescription(slider, value)
        }
        panel.volumeInfo.isVisible = kiosk || count == 0 || limited
        panel.volumeInfo.setText(when {
            count == 0 -> R.string.volume_fixed
            limited -> R.string.volume_limited
            else -> R.string.volume_detail
        })
        panel.accessibilitySetup.isVisible = kiosk && count > 0 && !AssistiveVolume.active
    }

    val order = listOf(Sound.MEDIA, Sound.ALARM, Sound.NOTIFICATION, Sound.RING,
        Sound.CALL, Sound.SYSTEM, Sound.DTMF, Sound.ACCESSIBILITY)
    for (sound in order) {
        if (!sound.adjustable || levels.read(sound) == null) continue
        val row = VolumeChannelBinding.inflate(layoutInflater, panel.channels, true)
        channels[sound] = row
        row.channelName.setText(sound.label)
        val controls = row.volumeSlider
        val slider = controls.channelLevel
        slider.contentDescription = getString(sound.label)
        slider.onDisplayChange = { controls.updateButtons(sound) }
        slider.onCommit = { value ->
            if (dialog.isShowing && slider.isEnabled) {
                if (levels.apply(sound, value, steps = true) != Outcome.APPLIED) note(R.string.not_supported)
                // Android can round, link or reject a change. Always show its actual readings.
                refresh()
            }
        }
        controls.channelStart.setOnClickListener {
            if (slider.editing) slider.step(-1)
            else if (dialog.isShowing && slider.isEnabled) {
                val muted = levels.muted(sound) ?: return@setOnClickListener
                if (!levels.mute(sound, !muted)) {
                    noMute.add(sound)
                    note(R.string.not_supported)
                }
                refresh()
            }
        }
        controls.channelIncrease.contentDescription = getString(R.string.volume_increase, getString(sound.label))
        controls.channelIncrease.setOnClickListener { slider.step(1) }
    }
    panel.accessibilitySetup.setOnClickListener {
        if (protection.locked) note(R.string.stop_first)
        else confirm(R.string.volume_access, R.string.access_prompt, R.string.access_open) {
            runCatching { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
                .onFailure { note(R.string.not_supported) }
        }
    }
    refresh()
    dialog.window?.apply {
        addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        viewBrightness(this@showVolumeAdjustments.window.attributes.screenBrightness)
    }
    dialog.show()
    // Hardware volume keys can change the system levels while this window is open.
    val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) {
            if (dialog.isShowing) refresh()
        }
    }
    contentResolver.registerContentObserver(Settings.System.CONTENT_URI, true, observer)
    dialog.inControls(this) { contentResolver.unregisterContentObserver(observer) }
}
