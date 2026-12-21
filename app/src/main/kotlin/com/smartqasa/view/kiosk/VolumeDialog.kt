package com.smartqasa.view.kiosk

import android.content.Intent
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.WindowManager
import android.widget.SeekBar
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.smartqasa.view.R
import com.smartqasa.view.databinding.VolumeChannelBinding
import com.smartqasa.view.databinding.VolumePanelBinding
import com.smartqasa.view.mobile.Outcome

/** One local editor. Levels belong to Android and can change together on the same output. */
internal fun AppCompatActivity.showVolumeAdjustments(levels: Levels, protection: Protection) {
    val panel = VolumePanelBinding.inflate(layoutInflater)
    val dialog = MaterialAlertDialogBuilder(this)
        .setTitle(R.string.volume_adjustments)
        .setView(panel.root)
        .setPositiveButton(R.string.volume_done, null)
        .create()
    val channels = linkedMapOf<Sound, VolumeChannelBinding>()

    fun refresh() {
        var limited = false
        var count = 0
        for ((sound, row) in channels) {
            val level = levels.read(sound)
            row.root.isVisible = level != null
            if (level == null) continue
            count++
            val slider = row.channelLevel
            slider.isEnabled = !levels.restricted(sound)
            if (!slider.isEnabled) limited = true
            row.root.alpha = if (slider.isEnabled) 1f else 0.55f
            // Use real stream steps, including the minimum for voice calls.
            slider.max = level.maximum
            slider.min = level.minimum
            slider.progress = level.current
            val value = getString(R.string.percent, level.percent)
            row.channelPercent.text = value
            ViewCompat.setStateDescription(slider, value)
        }
        panel.volumeInfo.setText(when {
            count == 0 -> R.string.volume_fixed
            limited -> R.string.volume_limited
            else -> R.string.volume_detail
        })
        panel.accessibilitySetup.isVisible = count > 0 && !AssistiveVolume.active
    }

    val order = listOf(Sound.MEDIA, Sound.ALARM, Sound.NOTIFICATION, Sound.RING,
        Sound.CALL, Sound.SYSTEM, Sound.DTMF, Sound.ACCESSIBILITY)
    for (sound in order) {
        if (!sound.adjustable || levels.read(sound) == null) continue
        val row = VolumeChannelBinding.inflate(layoutInflater, panel.channels, true)
        channels[sound] = row
        row.channelName.setText(sound.label)
        row.channelLevel.contentDescription = getString(sound.label)
        row.channelLevel.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, value: Int, fromUser: Boolean) {
                if (!fromUser || !dialog.isShowing || !bar.isEnabled) return
                if (levels.apply(sound, value, steps = true) != Outcome.APPLIED) note(R.string.not_supported)
                // Android can round, link or reject a change. Always show its actual readings.
                refresh()
            }
            override fun onStartTrackingTouch(bar: SeekBar) = Unit
            override fun onStopTrackingTouch(bar: SeekBar) = Unit
        })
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
