package com.smartqasa.view.updates

import androidx.appcompat.app.AppCompatActivity
import com.smartqasa.view.BuildConfig
import com.smartqasa.view.Configuration
import com.smartqasa.view.R
import com.smartqasa.view.kiosk.DeviceSettings
import com.smartqasa.view.kiosk.confirm
import com.smartqasa.view.kiosk.menu
import com.smartqasa.view.kiosk.note
import com.smartqasa.view.mobile.Outcome

internal fun DeviceSettings.updateRows(host: AppCompatActivity, config: Configuration,
    eligible: (Configuration) -> Boolean, save: (Configuration) -> Unit) {
    val log = UpdateLog(host)
    val state = log.report(config)
    fun label(id: Int) = host.getString(id)
    fun toggle(on: Boolean) = label(if (on) R.string.option_on else R.string.option_off)
    fun check(trigger: Trigger) {
        val result = Updates.request(host, config, trigger)
        if (result != Outcome.REQUESTED && result != Outcome.BUSY) return host.note(R.string.not_supported)
    }

    status {
        val report = log.report(config)
        val hint = when {
            !config.beta && report.latest == "No release" -> R.string.update_no_stable
            config.remoteUpdates -> R.string.update_ready
            config.localMessagesOnly || config.webhook.isNullOrBlank() || config.credential.isNullOrBlank() ->
                R.string.update_secure
            else -> null
        }
        buildString {
            append(host.getString(R.string.update_info, BuildConfig.VERSION_NAME))
            if (log.checked(config.beta) > 0)
                append("\n").append(host.getString(R.string.update_latest, report.channel, report.latest))
            append("\n\n").append(if (report.status == "Not checked")
                host.getString(R.string.update_unchecked, report.channel) else report.status)
            if (hint != null) append("\n\n").append(label(hint))
        }
    }
    section(R.string.update_manual)
    row(R.string.update_channel, state.channel, R.id.releaseChannel) {
        host.menu(R.string.update_channel, listOf(
            label(R.string.update_stable) to { save(config.copy(beta = false)) },
            label(R.string.update_beta) to {
                host.confirm(R.string.update_beta, R.string.update_beta_warning, R.string.update_use_beta) {
                    save(config.copy(beta = true))
                }
            }
        ))
    }
    row(R.string.update_check, id = R.id.checkUpdate) { check(Trigger.CHECK) }
    row(R.string.update_install, id = R.id.installUpdate) {
        host.confirm(R.string.update_install, R.string.update_confirm, R.string.update_now) { check(Trigger.INSTALL) }
    }
    section(R.string.update_permissions)
    row(R.string.update_overnight, toggle(config.overnight)) {
        if (config.overnight) save(config.copy(overnight = false))
        else host.confirm(R.string.update_overnight, R.string.update_overnight_detail, R.string.enable_option) {
            save(config.copy(overnight = true))
        }
    }
    row(R.string.update_remote, toggle(config.remoteUpdates), R.id.remoteUpdates) {
        if (config.remoteUpdates) save(config.copy(remoteUpdates = false))
        else if (eligible(config)) {
            host.confirm(R.string.update_remote, R.string.update_remote_detail, R.string.remote_enable) {
                save(config.copy(remoteUpdates = true))
            }
        }
    }
}
