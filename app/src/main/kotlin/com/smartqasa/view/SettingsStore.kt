package com.smartqasa.view

import android.content.Context
import androidx.core.content.edit
import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.core.DisplayMode
import com.smartqasa.view.core.HomeNetwork
import com.smartqasa.view.core.linkOrigin
import java.util.UUID

class Configuration(
    val dashboard: Dashboard,
    val display: DisplayMode,
    val credential: String? = null,
    val network: String? = null,
    val remote: String? = null,
    val webhook: String? = null,
    val reports: Boolean = false,
    val commands: Boolean = false,
    val remoteDisplay: Boolean = false,
    val remoteAudio: Boolean = false,
    val remoteUpdates: Boolean = false,
    val beta: Boolean = false,
    val overnight: Boolean = false,
) {
    fun copy(
        dashboard: Dashboard = this.dashboard,
        display: DisplayMode = this.display,
        credential: String? = this.credential,
        network: String? = this.network,
        webhook: String? = this.webhook,
        reports: Boolean = this.reports,
        commands: Boolean = this.commands,
        remoteDisplay: Boolean = this.remoteDisplay,
        remoteAudio: Boolean = this.remoteAudio,
        remoteUpdates: Boolean = this.remoteUpdates,
        beta: Boolean = this.beta,
        overnight: Boolean = this.overnight,
    ) = Configuration(dashboard, display, credential, network, remote, webhook, reports, commands, remoteDisplay,
        remoteAudio, display.kiosk && remoteUpdates, beta, display.kiosk && overnight)

    val needsSecurityChoice get() = dashboard.usesHttp && !HomeNetwork.hasSecurityChoice(network) && linkOrigin(remote) == null

    fun route(current: String?) = HomeNetwork.route(dashboard, network, current, remote)

    /** Keep the dashboard on its own route. Push may only use an approved HTTPS origin. */
    fun controlRoute(current: String?): Dashboard? {
        val active = route(current) ?: return null
        if (!active.usesHttp) return active
        return linkOrigin(remote)?.let { Dashboard.forSetup(it) }
    }
}

class SettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences("view", Context.MODE_PRIVATE)

    fun read(): Configuration? {
        val home = Dashboard.forSetup(prefs.getString("address", null) ?: return null) ?: return null
        val brightness = prefs.getInt("brightness", 0).takeIf { it in 0..100 } ?: 0
        return Configuration(home, DisplayMode(
            kiosk = prefs.getBoolean("kiosk", false),
            keepAwake = prefs.getBoolean("awake", true),
            brightness = brightness,
        ), prefs.getString("credential", null), prefs.getString("network", null),
            linkOrigin(prefs.getString("remote", null)), prefs.getString("webhook", null),
            prefs.getBoolean("reports", false), prefs.getBoolean("commands", false),
            prefs.getBoolean("remoteDisplay", false), prefs.getBoolean("remoteAudio", false),
            prefs.getBoolean("remoteUpdates", false), prefs.getBoolean("beta", false),
            prefs.getBoolean("overnight", false))
    }

    fun installationId(origin: String): String {
        val key = "installation:$origin"
        return prefs.getString(key, null) ?: UUID.randomUUID().toString().also {
            prefs.edit { putString(key, it) }
        }
    }

    internal fun rememberLocalAlias(saved: Configuration, local: Dashboard): Boolean {
        val installation = prefs.getString("installation:" + saved.dashboard.origin, null) ?: return false
        val key = "installation:" + local.origin
        if (prefs.getString(key, installation) != installation) return false
        prefs.edit { putString(key, installation) }
        return true
    }

    fun save(config: Configuration) = prefs.edit {
        putString("address", config.dashboard.url)
        putBoolean("kiosk", config.display.kiosk)
        putBoolean("awake", config.display.keepAwake)
        putInt("brightness", config.display.brightness)
        putString("credential", config.credential)
        putString("network", config.network)
        putString("remote", config.remote)
        putString("webhook", config.webhook)
        putBoolean("reports", config.reports)
        putBoolean("commands", config.commands)
        putBoolean("remoteDisplay", config.remoteDisplay)
        putBoolean("remoteAudio", config.remoteAudio)
        putBoolean("remoteUpdates", config.display.kiosk && config.remoteUpdates)
        putBoolean("beta", config.beta)
        putBoolean("overnight", config.display.kiosk && config.overnight)
    }
}
