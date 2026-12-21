package com.smartqasa.view

import android.content.Context
import androidx.core.content.edit
import com.smartqasa.view.connection.internalUrl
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
    commands: Boolean = false,
    remoteDisplay: Boolean = false,
    remoteAudio: Boolean = false,
    remoteUpdates: Boolean = false,
    val beta: Boolean = false,
    val overnight: Boolean = false,
    val internalOrigin: String? = null,
    val shareLocation: Boolean = false,
    localAccess: Boolean = false,
    capture: Boolean = false,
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
        internalOrigin: String? = this.internalOrigin,
        shareLocation: Boolean = this.shareLocation,
        localAccess: Boolean = this.localAccess,
        capture: Boolean = this.capture,
    ) = Configuration(dashboard, display, credential, network, remote, webhook, reports,
        this.display.kiosk && commands, this.display.kiosk && remoteDisplay,
        this.display.kiosk && remoteAudio, this.display.kiosk && remoteUpdates,
        beta, display.kiosk && overnight, internalOrigin, shareLocation,
        localAccess && network == this.network && dashboard.origin == this.dashboard.origin &&
            internalOrigin == this.internalOrigin && webhook == this.webhook && credential == this.credential,
        capture && this.display.kiosk && display.kiosk && network == this.network && dashboard.url == this.dashboard.url &&
            internalOrigin == this.internalOrigin && webhook == this.webhook && credential == this.credential)

    val needsSecurityChoice get() = dashboard.usesHttp && !HomeNetwork.hasSecurityChoice(network) && linkOrigin(remote) == null

    val canEditInternal get() = !dashboard.usesHttp && !credential.isNullOrBlank() && !webhook.isNullOrBlank()
    val canEditConnection get() = dashboard.usesHttp || remote != null || canEditInternal
    val httpOnly get() = dashboard.usesHttp && linkOrigin(remote) == null
    val registered get() = !webhook.isNullOrBlank() && !credential.isNullOrBlank()
    val localHttp get() = (if (dashboard.usesHttp) dashboard else internalUrl(internalOrigin))
        ?.takeIf { it.local && it.usesHttp }
    // An independent grant for this registration, HTTP origin and home rule. A dashboard
    // exception, existing HTTPS permission or old foreground text opt-in is never a grant.
    val localAccess = localAccess && registered && localHttp != null && HomeNetwork.trusted(network)
    val deliveryEnabled get() = registered && (!httpOnly || localAccess)
    val foregroundTextOnly get() = registered && httpOnly && !localAccess
    // A change of Wi-Fi policy (or removing Link) must not carry enabled controls into
    // the foreground-text path and silently re-enable them on the next approval.
    private val administrative = display.kiosk && !foregroundTextOnly
    val commands = commands && administrative
    val remoteDisplay = remoteDisplay && administrative
    val remoteAudio = remoteAudio && administrative
    val remoteUpdates = remoteUpdates && administrative
    val capture = capture && display.kiosk && reports && deliveryEnabled
    val controlsEnabled get() = display.kiosk && deliveryEnabled &&
        (commands || remoteAudio || capture || remoteDisplay || remoteUpdates)

    fun sameDelivery(other: Configuration) = dashboard.origin == other.dashboard.origin &&
        display.kiosk == other.display.kiosk && capture == other.capture &&
        internalOrigin == other.internalOrigin && remote == other.remote && network == other.network &&
        credential == other.credential && webhook == other.webhook && localAccess == other.localAccess

    fun route(current: String?): Dashboard? {
        if (internalOrigin != null && !dashboard.usesHttp && HomeNetwork.trusted(network) && network == current) {
            return internalUrl(internalOrigin)?.withPath(dashboard.path)
        }
        return HomeNetwork.route(dashboard, network, current, remote)
    }

    /** The secure route is also used by location sharing. Local delivery cannot change that policy. */
    fun controlRoute(current: String?): Dashboard? {
        val active = route(current) ?: return null
        if (!active.usesHttp) return active
        return linkOrigin(remote)?.let { Dashboard.forSetup(it) } ?: dashboard.takeUnless { it.usesHttp }
    }

    /** Choose before connecting. A failed HTTPS connection never authorizes a different route. */
    fun deliveryRoute(current: String?): Dashboard? {
        if (localAccess && network == current) return localHttp
        return controlRoute(current)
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
            prefs.getBoolean("overnight", false), internalUrl(prefs.getString("internalOrigin", null))?.origin,
            prefs.getBoolean("shareLocation", false), prefs.getBoolean("localAccess", false),
            prefs.getBoolean("dashboardCapture", false))
    }

    fun installationId(origin: String): String {
        val key = "installation:$origin"
        return prefs.getString(key, null) ?: UUID.randomUUID().toString().also {
            prefs.edit { putString(key, it) }
        }
    }

    fun save(config: Configuration) = prefs.edit {
        putString("address", config.dashboard.url)
        putString("internalOrigin", config.internalOrigin)
        putBoolean("shareLocation", config.shareLocation)
        putBoolean("localAccess", config.localAccess)
        putBoolean("dashboardCapture", config.capture)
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
