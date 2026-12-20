package com.smartqasa.view

import android.app.ActivityManager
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
        changeServer: () -> Unit,
        changeNetwork: () -> Unit,
        manage: () -> Unit,
        device: () -> Unit,
        onSave: (Configuration) -> Unit,
    ) {
        val ui = ActivitySettingsBinding.inflate(activity.layoutInflater)
        activity.fitScreen(ui.root)
        val display = saved.display
        with(ui) {
            server.text = saved.dashboard.origin
            path.setText(saved.dashboard.path)
            path.doAfterTextChanged { pathLayout.error = null }
            clear.isVisible = true
            reports.isVisible = saved.webhook != null
            reportDetail.isVisible = reports.isVisible
            reports.isChecked = saved.reports
            maintenance.setOnClickListener { manage() }
            deviceControls.setOnClickListener { device() }
            ui.changeServer.setOnClickListener { changeServer.invoke() }
            editNetwork.isVisible = saved.dashboard.usesHttp || saved.remote != null
            editNetwork.setOnClickListener { changeNetwork() }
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
            help.setOnClickListener { activity.signInHelp(kiosk = false) }
            privacyPolicy.setOnClickListener { activity.showPrivacyPolicy() }
            open.setOnClickListener {
                val site = saved.dashboard.withPath(path.text.toString())
                if (site == null) {
                    pathLayout.error = activity.getString(R.string.path_invalid)
                    path.requestFocus()
                } else {
                    val mode = DisplayMode(confirmed && kiosk.isChecked, keepAwake.isChecked, brightness.value.toInt())
                    val latest = SettingsStore(activity).read() ?: saved
                    onSave(latest.copy(dashboard = site, display = mode, reports = reports.isChecked))
                }
            }
            clear.setOnClickListener { confirmReset() }
        }
    }

    private fun brightnessLabel(value: Float) = if (value == 0f) activity.getString(R.string.follow_system)
        else activity.getString(R.string.percent, value.toInt())

    private fun confirmReset() {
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
