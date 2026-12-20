package com.smartqasa.view.updates

import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.smartqasa.view.BuildConfig
import com.smartqasa.view.Configuration
import com.smartqasa.view.R
import com.smartqasa.view.kiosk.DeviceSettings
import com.smartqasa.view.kiosk.confirm
import com.smartqasa.view.kiosk.inControls
import com.smartqasa.view.kiosk.menu
import com.smartqasa.view.kiosk.note
import com.smartqasa.view.mobile.Outcome
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal fun DeviceSettings.updateRows(host: AppCompatActivity, config: Configuration,
    eligible: (Configuration) -> Boolean, save: (Configuration) -> Unit) {
    val log = UpdateLog(host)
    val state = log.report(config)
    fun label(id: Int) = host.getString(id)
    fun toggle(on: Boolean) = label(if (on) R.string.option_on else R.string.option_off)
    fun check(trigger: Trigger) {
        val result = Updates.request(host, config, trigger)
        if (result != Outcome.REQUESTED && result != Outcome.BUSY) return host.note(R.string.not_supported)
        fun details() = log.report(config).let {
            host.getString(R.string.update_info, BuildConfig.VERSION_NAME, it.channel, it.latest, it.status)
        }
        val dialog = MaterialAlertDialogBuilder(host).setTitle(R.string.update_title)
            .setMessage(details()).setPositiveButton(R.string.close, null).show().inControls(host)
        host.lifecycleScope.launch {
            while (dialog.isShowing) {
                delay(600)
                if (dialog.isShowing) dialog.setMessage(details())
            }
        }
    }

    section(R.string.update_title)
    row(R.string.update_check, BuildConfig.VERSION_NAME) { check(Trigger.CHECK) }
    row(R.string.update_install, state.latest) {
        host.confirm(R.string.update_install, R.string.update_confirm, R.string.update_now) { check(Trigger.INSTALL) }
    }
    row(R.string.update_channel, state.channel) {
        host.menu(R.string.update_channel, listOf(
            label(R.string.update_stable) to { save(config.copy(beta = false)) },
            label(R.string.update_beta) to {
                host.confirm(R.string.update_beta, R.string.update_beta_warning, R.string.update_use_beta) {
                    save(config.copy(beta = true))
                }
            }
        ))
    }
    row(R.string.update_overnight, toggle(config.overnight)) {
        if (config.overnight) save(config.copy(overnight = false))
        else host.confirm(R.string.update_overnight, R.string.update_overnight_detail, R.string.enable_option) {
            save(config.copy(overnight = true))
        }
    }
    row(R.string.update_remote, toggle(config.remoteUpdates)) {
        if (config.remoteUpdates) save(config.copy(remoteUpdates = false))
        else if (eligible(config)) {
            host.confirm(R.string.update_remote, R.string.update_remote_detail, R.string.remote_enable) {
                save(config.copy(remoteUpdates = true))
            }
        }
    }
}
