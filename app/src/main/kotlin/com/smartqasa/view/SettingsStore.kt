package com.smartqasa.view

import android.content.Context
import androidx.core.content.edit
import com.smartqasa.view.connection.internalUrl
import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.core.DisplayMode
import com.smartqasa.view.core.HomeNetwork
import com.smartqasa.view.core.linkOrigin
import com.smartqasa.view.connection.ViewError

class Configuration(
    val dashboard: Dashboard,
    val display: DisplayMode,
    val credential: String? = null,
    val network: String? = null,
    val remote: String? = null,
    val installId: String? = null,
    val reports: Boolean = false,
    commands: Boolean = false,
    remoteDisplay: Boolean = false,
    remoteAudio: Boolean = false,
    remoteUpdates: Boolean = false,
    beta: Boolean = false,
    overnight: Boolean = false,
    val internalOrigin: String? = null,
    val shareLocation: Boolean = false,
    localAccess: Boolean = false,
    capture: Boolean = false,
    remoteProtection: Boolean = false,
) {
    fun copy(
        dashboard: Dashboard = this.dashboard,
        display: DisplayMode = this.display,
        credential: String? = this.credential,
        network: String? = this.network,
        installId: String? = this.installId,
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
        remoteProtection: Boolean = this.remoteProtection,
    ) = Configuration(dashboard, display, credential, network, remote, installId, reports,
        this.display.kiosk && commands, this.display.kiosk && remoteDisplay,
        this.display.kiosk && remoteAudio, this.display.kiosk && remoteUpdates,
        beta, display.kiosk && overnight, internalOrigin, shareLocation,
        localAccess && network == this.network && dashboard.origin == this.dashboard.origin &&
            internalOrigin == this.internalOrigin && installId == this.installId && credential == this.credential,
        capture && this.display.kiosk && display.kiosk && network == this.network && dashboard.url == this.dashboard.url &&
            internalOrigin == this.internalOrigin && installId == this.installId && credential == this.credential,
        remoteProtection && this.display.kiosk && network == this.network && dashboard.origin == this.dashboard.origin &&
            internalOrigin == this.internalOrigin && installId == this.installId && credential == this.credential &&
            this.localAccess == localAccess)

    val needsSecurityChoice get() = dashboard.usesHttp && !HomeNetwork.hasSecurityChoice(network) && linkOrigin(remote) == null

    val canEditInternal get() = !dashboard.usesHttp && !credential.isNullOrBlank() && !installId.isNullOrBlank()
    val canEditConnection get() = dashboard.usesHttp || remote != null || canEditInternal
    val httpOnly get() = dashboard.usesHttp && linkOrigin(remote) == null
    val registered get() = !installId.isNullOrBlank() && !credential.isNullOrBlank()
    val localHttp get() = (if (dashboard.usesHttp) dashboard else internalUrl(internalOrigin))
        ?.takeIf { it.local && it.usesHttp }
    // An independent grant for this registration, HTTP origin and home rule. A dashboard
    // exception, existing HTTPS permission or old foreground text opt-in is never a grant.
    val localAccess = localAccess && registered && localHttp != null && HomeNetwork.trusted(network)
    val deliveryEnabled get() = registered && (!httpOnly || localAccess)
    val foregroundTextOnly get() = registered && httpOnly && !localAccess
    // A change of Wi-Fi policy (or removing Link) must not carry enabled controls into
    // the foreground-text path and silently re-enable them on the next approval.
    private val administrative = Product.kiosk && display.kiosk && !foregroundTextOnly
    val commands = commands && administrative
    val remoteDisplay = remoteDisplay && administrative
    val remoteAudio = remoteAudio && administrative
    val remoteUpdates = Product.managed && remoteUpdates && administrative
    val beta = Product.managed && beta
    val overnight = Product.managed && display.kiosk && overnight
    val capture = capture && administrative && reports && deliveryEnabled
    val remoteProtection = Product.managed && remoteProtection && administrative && reports && deliveryEnabled
    val controlsEnabled get() = display.kiosk && deliveryEnabled &&
        (commands || remoteAudio || capture || remoteDisplay || remoteUpdates || remoteProtection)

    fun sameDelivery(other: Configuration) = dashboard.origin == other.dashboard.origin &&
        display.kiosk == other.display.kiosk && capture == other.capture && remoteProtection == other.remoteProtection &&
        internalOrigin == other.internalOrigin && remote == other.remote && network == other.network &&
        credential == other.credential && installId == other.installId && localAccess == other.localAccess

    fun route(current: String?): Dashboard? {
        if (internalOrigin != null && !dashboard.usesHttp && HomeNetwork.trusted(network) && network == current) {
            return internalUrl(internalOrigin)?.withPath(dashboard.path)
        }
        return HomeNetwork.route(dashboard, network, current, remote)
    }

    /** Registration and reports require the selected home network for local HTTP. */
    fun reportRoute(current: String?): Dashboard? = route(current)?.takeIf {
        !it.usesHttp || it.local && HomeNetwork.trusted(network) && current == network
    } ?: controlRoute(current)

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

    // This file survives HA logout, removal and new-home setup. Neither backup nor a
    // server response can create a new product. Only an existing installation can differ.
    private val installation = context.getSharedPreferences("installation", Context.MODE_PRIVATE)
    internal fun profile(): Boolean {
        if (!installation.contains("kiosk")) {
            val inherited = if (prefs.contains("address")) prefs.getBoolean("kiosk", false) else Product.kiosk
            installation.edit(commit = true) { putBoolean("kiosk", inherited) }
        }
        return installation.getBoolean("kiosk", Product.kiosk)
    }

    fun read(): Configuration? {
        val home = Dashboard.forSetup(prefs.getString("address", null) ?: return null) ?: return null
        val brightness = prefs.getInt("brightness", 0).takeIf { it in 0..100 } ?: 0
        val id = prefs.getString("installId", null)?.takeUnless(::revoked)
        return Configuration(home, DisplayMode(
            kiosk = profile(),
            keepAwake = prefs.getBoolean("awake", true),
            brightness = brightness,
        ), prefs.getString("credential", null), prefs.getString("network", null),
            linkOrigin(prefs.getString("remote", null)), id,
            prefs.getBoolean("reports", false), id != null && prefs.getBoolean("commands", false),
            id != null && prefs.getBoolean("remoteDisplay", false), id != null && prefs.getBoolean("remoteAudio", false),
            id != null && prefs.getBoolean("remoteUpdates", false), prefs.getBoolean("beta", false),
            prefs.getBoolean("overnight", false), internalUrl(prefs.getString("internalOrigin", null))?.origin,
            id != null && prefs.getBoolean("shareLocation", false), id != null && prefs.getBoolean("localAccess", false),
            id != null && prefs.getBoolean("dashboardCapture", false),
            id != null && prefs.getBoolean("remoteProtection", false))
    }

    internal fun revoked(id: String) = prefs.getBoolean("removed:$id", false)

    // Remember deletion even across process death or a late settings callback. Never
    // reuse a removed identity, even when returning to an earlier server.
    internal fun revoke(id: String) {
        prefs.edit(commit = true) { putBoolean("removed:$id", true) }
    }

    internal fun issue(id: String, error: ViewError?) = prefs.edit {
        putString("issue:$id", error?.name)
    }

    internal fun issue(id: String?) = id?.let { prefs.getString("issue:$it", null) }
    internal fun observe(listener: android.content.SharedPreferences.OnSharedPreferenceChangeListener) =
        prefs.registerOnSharedPreferenceChangeListener(listener)
    internal fun stopObserving(listener: android.content.SharedPreferences.OnSharedPreferenceChangeListener) =
        prefs.unregisterOnSharedPreferenceChangeListener(listener)

    fun save(config: Configuration) = prefs.edit {
        putString("address", config.dashboard.url)
        putString("internalOrigin", config.internalOrigin)
        putBoolean("shareLocation", config.shareLocation)
        putBoolean("localAccess", config.localAccess)
        putBoolean("dashboardCapture", config.capture)
        putBoolean("remoteProtection", config.remoteProtection)
        putBoolean("kiosk", installation.getBoolean("kiosk", config.display.kiosk))
        putBoolean("awake", config.display.keepAwake)
        putInt("brightness", config.display.brightness)
        putString("credential", config.credential)
        putString("network", config.network)
        putString("remote", config.remote)
        remove("webhook")
        putString("installId", config.installId?.takeUnless(::revoked))
        putBoolean("reports", config.reports)
        putBoolean("commands", config.commands)
        putBoolean("remoteDisplay", config.remoteDisplay)
        putBoolean("remoteAudio", config.remoteAudio)
        putBoolean("remoteUpdates", config.display.kiosk && config.remoteUpdates)
        putBoolean("beta", config.beta)
        putBoolean("overnight", config.display.kiosk && config.overnight)
    }
}
