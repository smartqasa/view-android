package com.smartqasa.view.updates

import android.content.Context
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.smartqasa.view.Configuration
import com.smartqasa.view.R
import com.smartqasa.view.kiosk.DeviceSettings
import com.smartqasa.view.mobile.Command
import com.smartqasa.view.mobile.Outcome
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

internal object Distribution : UpdatePolicy {
    override fun observe(host: AppCompatActivity, current: () -> Configuration?) {
        UpdateLog(host).reconcile(System.currentTimeMillis())
        host.lifecycleScope.launch {
            host.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                while (isActive) {
                    current()?.takeIf { it.overnight || it.remoteUpdates }?.let {
                        Updates.request(host, it, Trigger.PERIODIC)
                    }
                    delay(900_000L)
                }
            }
        }
    }

    override fun schedule(context: Context, home: Configuration) {
        Updates.schedule(context, home)
    }

    override fun changed(context: Context, previous: Configuration, home: Configuration) {
        if (previous.overnight != home.overnight) schedule(context, home)
        if (previous.beta != home.beta || !previous.remoteUpdates && home.remoteUpdates ||
            !previous.overnight && home.overnight) Updates.request(context, home, Trigger.CHECK)
    }

    override fun report(context: Context, home: Configuration) =
        if (Updates.supported(context, home)) UpdateLog(context).report(home) else null

    override fun settings(page: DeviceSettings, host: AppCompatActivity, home: Configuration, local: () -> Unit,
        withAccess: ((Configuration) -> Unit) -> Unit, save: (Configuration) -> Unit) {
        if (Updates.supported(host, home)) page.category(R.string.update_title, R.string.updates_summary,
            R.drawable.ic_update, R.id.viewUpdates) {
            local()
            updateRows(host, home, withAccess, save)
        }
    }

    override fun command(context: Context, home: Configuration, command: Command,
        save: (Configuration) -> Unit): Outcome {
        if (!Updates.supported(context, home)) return Outcome.UNSUPPORTED
        if (!home.remoteUpdates || !home.deliveryEnabled) return Outcome.DENIED
        when (command) {
            Command.CHECK_UPDATE, Command.UPDATE_VIEW -> return Updates.request(context, home,
                if (command == Command.CHECK_UPDATE) Trigger.CHECK else Trigger.INSTALL, remote = true)
            Command.CHANNEL_STABLE, Command.CHANNEL_BETA -> save(home.copy(beta = command == Command.CHANNEL_BETA))
            Command.OVERNIGHT_ON, Command.OVERNIGHT_OFF -> save(home.copy(overnight = command == Command.OVERNIGHT_ON))
            else -> return Outcome.DENIED
        }
        return Outcome.APPLIED
    }
}
