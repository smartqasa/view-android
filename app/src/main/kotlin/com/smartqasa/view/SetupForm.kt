package com.smartqasa.view

import android.app.ActivityManager
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.Toast
import androidx.activity.addCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.smartqasa.view.core.DisplayMode
import com.smartqasa.view.databinding.ActivitySettingsBinding
import com.smartqasa.view.databinding.DashboardPathBinding
import com.smartqasa.view.kiosk.inControls

internal fun AppCompatActivity.confirmDiscard(discard: () -> Unit) {
    MaterialAlertDialogBuilder(this)
        .setTitle(R.string.discard_title)
        .setNegativeButton(R.string.keep_editing, null)
        .setPositiveButton(R.string.discard_changes) { _, _ -> discard() }
        .show().inControls(this)
}

fun AppCompatActivity.confirmKiosk(accept: () -> Unit) {
    MaterialAlertDialogBuilder(this)
        .setTitle(R.string.confirm_kiosk)
        .setMessage(R.string.confirm_detail)
        .setNegativeButton(R.string.go_back, null)
        .setPositiveButton(R.string.confirm_yes) { _, _ -> accept() }
        .show()
}

/** Settings edits stay on the saved origin. A different server requires fresh authentication. */
class SetupForm(private val activity: AppCompatActivity) {
    fun mode(saved: Configuration, onSave: (Configuration) -> Unit): ActivitySettingsBinding {
        val ui = ActivitySettingsBinding.inflate(activity.layoutInflater)
        val display = saved.display
        with(ui) {
            var confirmed = false
            fun updateMode(active: Boolean) {
                displayOptions.isVisible = active
                open.isVisible = active
                modeInfo.setText(if (active) R.string.kiosk_info else R.string.phone_info)
            }
            modes.check(R.id.phone)
            updateMode(false)
            modes.addOnButtonCheckedListener { _, id, checked ->
                if (!checked) return@addOnButtonCheckedListener
                if (id == R.id.kiosk && !confirmed) {
                    modes.check(R.id.phone)
                    activity.confirmKiosk {
                        confirmed = true
                        modes.check(R.id.kiosk)
                    }
                } else {
                    confirmed = id == R.id.kiosk
                    updateMode(confirmed)
                }
            }
            keepAwake.isChecked = display.keepAwake
            brightness.value = display.brightness.toFloat()
            brightnessValue.text = brightnessLabel(brightness.value)
            brightness.setLabelFormatter(::brightnessLabel)
            brightness.addOnChangeListener { _, value, _ -> brightnessValue.text = brightnessLabel(value) }
            open.setOnClickListener {
                if (!confirmed || !kiosk.isChecked) return@setOnClickListener
                val latest = SettingsStore(activity).read() ?: return@setOnClickListener
                if (latest.dashboard.origin != saved.dashboard.origin || latest.display.kiosk) return@setOnClickListener
                onSave(latest.copy(display = DisplayMode(true, keepAwake.isChecked, brightness.value.toInt())))
            }
        }
        return ui
    }

    fun path(saved: Configuration, apply: (Configuration) -> Unit) {
        val ui = DashboardPathBinding.inflate(activity.layoutInflater)
        val original = saved.dashboard.path
        ui.path.setText(original)
        ui.path.setSelection(original.length)
        ui.path.requestFocus()
        val dialog = MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.dashboard_path)
            .setView(ui.root)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.apply_value, null).create()
        dialog.setCanceledOnTouchOutside(false)
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
        dialog.show()
        dialog.inControls(activity)
        fun changed() = ui.path.text.toString() != original
        val button = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
        button.isEnabled = false
        ui.path.doAfterTextChanged {
            ui.pathLayout.error = null
            button.isEnabled = changed()
        }
        dialog.onBackPressedDispatcher.addCallback {
            if (changed()) activity.confirmDiscard { dialog.dismiss() } else dialog.dismiss()
        }
        button.setOnClickListener {
            val latest = SettingsStore(activity).read() ?: return@setOnClickListener
            if (latest.dashboard.origin != saved.dashboard.origin || latest.display.kiosk) return@setOnClickListener
            val site = latest.dashboard.withPath(ui.path.text.toString())
            if (site == null) {
                ui.pathLayout.error = activity.getString(R.string.path_invalid)
                ui.path.requestFocus()
            } else {
                dialog.dismiss()
                apply(latest.copy(dashboard = site))
            }
        }
        ui.path.setOnEditorActionListener { _, action, _ ->
            if (action != EditorInfo.IME_ACTION_DONE) false
            else {
                if (button.isEnabled) button.performClick() else dialog.dismiss()
                true
            }
        }
    }

    private fun brightnessLabel(value: Float) = if (value == 0f) activity.getString(R.string.follow_system)
        else activity.getString(R.string.percent, value.toInt())

    fun confirmReset() {
        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.clear_title)
            .setMessage(R.string.clear_message)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.clear_data) { _, _ ->
                val cleared = runCatching { activity.getSystemService(ActivityManager::class.java).clearApplicationUserData() }
                if (cleared.getOrDefault(false).not()) {
                    Toast.makeText(activity, R.string.clear_failed, Toast.LENGTH_LONG).show()
                }
            }.show()
    }
}
