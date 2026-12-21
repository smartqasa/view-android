package com.smartqasa.view

import android.app.ActivityManager
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.smartqasa.view.core.DisplayMode
import com.smartqasa.view.databinding.ActivitySettingsBinding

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
    fun show(
        saved: Configuration,
        modeOnly: Boolean,
        changeServer: () -> Unit,
        onSave: (Configuration) -> Unit,
    ): View {
        val ui = ActivitySettingsBinding.inflate(activity.layoutInflater)
        val display = saved.display
        with(ui) {
            server.text = saved.dashboard.origin
            path.setText(saved.dashboard.path)
            path.doAfterTextChanged { pathLayout.error = null }
            server.isVisible = !modeOnly
            ui.changeServer.isVisible = !modeOnly
            pathLayout.isVisible = !modeOnly
            modeLabel.isVisible = modeOnly
            modes.isVisible = modeOnly
            modeInfo.isVisible = modeOnly
            reports.isVisible = !modeOnly && saved.webhook != null
            reportDetail.isVisible = reports.isVisible
            reports.isChecked = saved.reports
            ui.changeServer.setOnClickListener { changeServer.invoke() }
            var confirmed = display.kiosk
            fun updateMode(active: Boolean) {
                displayOptions.isVisible = active
                modeInfo.setText(if (active) R.string.kiosk_info else R.string.phone_info)
            }
            modes.check(if (confirmed) R.id.kiosk else R.id.phone)
            updateMode(confirmed)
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
                val latest = SettingsStore(activity).read() ?: return@setOnClickListener
                if (latest.dashboard.origin != saved.dashboard.origin || latest.display.kiosk) return@setOnClickListener
                if (modeOnly) {
                    val mode = DisplayMode(confirmed && kiosk.isChecked, keepAwake.isChecked, brightness.value.toInt())
                    onSave(latest.copy(display = mode))
                    return@setOnClickListener
                }
                val site = latest.dashboard.withPath(path.text.toString())
                if (site == null) {
                    pathLayout.error = activity.getString(R.string.path_invalid)
                    path.requestFocus()
                } else {
                    onSave(latest.copy(dashboard = site, reports = reports.isChecked))
                }
            }
        }
        return ui.root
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
