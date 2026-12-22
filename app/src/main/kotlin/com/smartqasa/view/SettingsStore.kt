package com.smartqasa.view

import android.content.Context
import androidx.core.content.edit
import com.smartqasa.view.connection.internalUrl
import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.core.DisplayMode
import com.smartqasa.view.core.HomeNetwork
import com.smartqasa.view.core.linkOrigin
import com.smartqasa.view.connection.ViewError
import com.smartqasa.view.mobile.ManagedDevice

/** First-registration choices that can wait for permission to use the home network. */
enum class ManagedGrant(val ownerOnly: Boolean = false) {
    UPDATES(true), MAINTENANCE, FINDER, CAPTURE, REBOOT(true), DISPLAY, VOLUME, PROTECTION(true), APPS(true)
}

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
    remoteReboot: Boolean = false,
    pending: Set<ManagedGrant> = emptySet(),
    manageApps: Boolean = false,
    localApps: Boolean = false,
    phoneSensors: Set<String> = emptySet(),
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
        remoteReboot: Boolean = this.remoteReboot,
        pending: Set<ManagedGrant> = this.pending,
        manageApps: Boolean = this.manageApps,
        phoneSensors: Set<String> = this.phoneSensors,
    ): Configuration {
        val sameHome = this.display.kiosk == display.kiosk && installId == this.installId &&
            dashboard.origin == this.dashboard.origin
        val sameRegistration = sameHome && display.kiosk
        val sameRoute = sameHome && credential == this.credential && network == this.network &&
            internalOrigin == this.internalOrigin
        return Configuration(dashboard, display, credential, network, remote, installId, reports,
            sameRegistration && commands, sameRegistration && remoteDisplay,
            sameRegistration && remoteAudio, sameRegistration && remoteUpdates,
            beta, display.kiosk && overnight, internalOrigin, shareLocation,
            localAccess && network == this.network && dashboard.origin == this.dashboard.origin &&
                internalOrigin == this.internalOrigin && installId == this.installId && credential == this.credential,
            capture && sameRoute && dashboard.url == this.dashboard.url,
            remoteProtection && sameRoute && this.localAccess == localAccess,
            remoteReboot && sameRegistration,
            if (sameRoute && remote == this.remote && dashboard.url == this.dashboard.url) pending else emptySet(),
            manageApps && sameRoute && remote == this.remote,
            // Only the app management switch can extend a grant to an already approved LAN.
            localApps || (!this.manageApps && manageApps && this.localAccess),
            if (sameHome) phoneSensors else emptySet())
    }

    val needsSecurityChoice get() = dashboard.usesHttp && !HomeNetwork.hasSecurityChoice(network) && linkOrigin(remote) == null

    val canEditInternal get() = !dashboard.usesHttp && !credential.isNullOrBlank() && !installId.isNullOrBlank()
    val canEditConnection get() = dashboard.usesHttp || remote != null || canEditInternal
    val httpOnly get() = dashboard.usesHttp && linkOrigin(remote) == null
    val registered get() = !installId.isNullOrBlank() && !credential.isNullOrBlank()
    // Keep choices when sharing is paused. Only the registered personal app can use them.
    val phoneSensors: Set<String> = if (!Product.kiosk && !display.kiosk && registered && phoneSensors.isNotEmpty())
        phoneSensors.intersect(PhoneSensorChoices.keys) else emptySet()
    val localHttp get() = (if (dashboard.usesHttp) dashboard else internalUrl(internalOrigin))
        ?.takeIf { it.local && it.usesHttp }
    // An independent grant for this registration, HTTP origin and home rule. A dashboard
    // exception, existing HTTPS permission or old foreground text opt-in is never a grant.
    val localAccess = localAccess && registered && localHttp != null && HomeNetwork.trusted(network)
    val secureHome get() = registered && (!dashboard.usesHttp || linkOrigin(remote) != null)
    val manageApps = Product.managed && display.kiosk && manageApps &&
        (secureHome || this.localAccess && localApps)
    val localApps = this.manageApps && this.localAccess && localApps
    val deliveryEnabled get() = registered && (!httpOnly || localAccess)
    val foregroundTextOnly get() = registered && httpOnly && !localAccess
    // A change of Wi-Fi policy (or removing Link) must not carry enabled controls into
    // the foreground-text path and silently re-enable them on the next approval.
    private val administrative = Product.kiosk && display.kiosk && !foregroundTextOnly
    val commands = commands && administrative
    val remoteDisplay = remoteDisplay && administrative
    val remoteAudio = remoteAudio && administrative
    val remoteUpdates = Product.managed && remoteUpdates && administrative
    val remoteReboot = Product.managed && remoteReboot && administrative && deliveryEnabled
    val pending = if (foregroundTextOnly) pending.filterTo(mutableSetOf()) {
        when (it) {
            ManagedGrant.FINDER -> true
            ManagedGrant.CAPTURE -> Product.kiosk && display.kiosk && reports
            ManagedGrant.PROTECTION -> Product.managed && display.kiosk && reports
            else -> Product.kiosk && display.kiosk && (!it.ownerOnly || Product.managed)
        }
    } else emptySet()
    val beta = Product.managed && beta
    val overnight = Product.managed && display.kiosk && overnight
    val capture = capture && administrative && reports && deliveryEnabled
    val remoteProtection = Product.managed && remoteProtection && administrative && reports && deliveryEnabled
    val controlsEnabled get() = display.kiosk && deliveryEnabled &&
        (commands || remoteAudio || capture || remoteDisplay || remoteUpdates || remoteReboot || remoteProtection)

    internal fun withManagedChoices(choices: Set<ManagedGrant>): Configuration {
        check(registered && display.kiosk == Product.kiosk)
        if (foregroundTextOnly) return copy(pending = choices)
        return copy(remoteDisplay = ManagedGrant.DISPLAY in choices, remoteAudio = ManagedGrant.VOLUME in choices,
            commands = ManagedGrant.MAINTENANCE in choices, remoteUpdates = ManagedGrant.UPDATES in choices,
            remoteReboot = ManagedGrant.REBOOT in choices, capture = ManagedGrant.CAPTURE in choices,
            remoteProtection = ManagedGrant.PROTECTION in choices, manageApps = ManagedGrant.APPS in choices,
            pending = emptySet())
    }

    fun sameDelivery(other: Configuration) = dashboard.origin == other.dashboard.origin &&
        display.kiosk == other.display.kiosk && capture == other.capture && remoteProtection == other.remoteProtection &&
        internalOrigin == other.internalOrigin && remote == other.remote && network == other.network &&
        manageApps == other.manageApps && localApps == other.localApps &&
        credential == other.credential && installId == other.installId && localAccess == other.localAccess

    fun route(current: String?): Dashboard? {
        if (internalOrigin != null && !dashboard.usesHttp && HomeNetwork.trusted(network) && network == current) {
            return internalUrl(internalOrigin)?.withPath(dashboard.path)
        }
        return HomeNetwork.route(dashboard, network, current, remote)
    }

    /** Tapping a shortcut needs a trusted dashboard, independent of status or remote control grants. */
    fun permitsAppTap(site: Dashboard, current: String?) = !credential.isNullOrBlank() &&
        route(current)?.origin == site.origin &&
        (!site.usesHttp || site.local && HomeNetwork.trusted(network) && current == network)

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

    fun allowsDelivery(current: String?, site: Dashboard) = deliveryRoute(current)?.origin == site.origin ||
        manageApps && !site.usesHttp && controlRoute(current)?.origin == site.origin

    /** Select the app route before connecting. A TLS failure never makes HTTP eligible. */
    fun appRoute(current: String?, legacyServer: Boolean = false): Dashboard? = when {
        !manageApps -> null
        localApps && network == current && !legacyServer -> localHttp
        else -> controlRoute(current)
    }

    /** Choose before connecting. A failed HTTPS connection never authorizes a different route. */
    fun deliveryRoute(current: String?): Dashboard? {
        if (localAccess && network == current) return localHttp
        return controlRoute(current)
    }
}

class SettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences("view", Context.MODE_PRIVATE)
    private val app = context.applicationContext

    // This file survives HA logout, removal and new-home setup. Neither backup nor a
    // server response can create a new product. Only an existing installation can differ.
    private val installation = context.getSharedPreferences("installation", Context.MODE_PRIVATE)
    // Every old home saved booleans even for untouched switches. No legacy false
    // can safely be distinguished from an opt-out. Never infer consent on read.
    internal val unconfigured get() = !prefs.contains("address") && !installation.getBoolean("configured", false)

    internal fun firstSetup(home: Configuration) = unconfigured && home.display.kiosk == Product.kiosk &&
        installation.getBoolean("kiosk", Product.kiosk) == Product.kiosk && home.installId?.let(::revoked) != true

    internal fun firstManagedSetup(home: Configuration) = Product.managed && home.registered &&
        firstSetup(home) && ManagedDevice(app).isOwner()

    internal fun profile(): Boolean {
        if (!installation.contains("kiosk")) {
            val inherited = if (prefs.contains("address")) prefs.getBoolean("kiosk", false) else Product.kiosk
            installation.edit(commit = true) { putBoolean("kiosk", inherited) }
        }
        return installation.getBoolean("kiosk", Product.kiosk)
    }

    fun read(): Configuration? {
        val home = Dashboard.forSetup(prefs.getString("address", null) ?: return null) ?: return null
        if (!installation.contains("configured")) installation.edit { putBoolean("configured", true) }
        val brightness = prefs.getInt("brightness", 0).takeIf { it in 0..100 } ?: 0
        val id = prefs.getString("installId", null)?.takeUnless(::revoked)
        val commands = id != null && prefs.getBoolean("commands", false)
        // Through beta.10, allowing maintenance also allowed reboot on owner tablets.
        val reboot = id != null && Product.managed && when {
            prefs.contains("remoteReboot") -> prefs.getBoolean("remoteReboot", false)
            else -> commands && ManagedDevice(app).canReboot()
        }
        val waiting = prefs.getStringSet("pendingManaged", null)
        return Configuration(home, DisplayMode(
            kiosk = profile(),
            keepAwake = prefs.getBoolean("awake", true),
            brightness = brightness,
        ), prefs.getString("credential", null), prefs.getString("network", null),
            linkOrigin(prefs.getString("remote", null)), id,
            prefs.getBoolean("reports", false), commands,
            id != null && prefs.getBoolean("remoteDisplay", false), id != null && prefs.getBoolean("remoteAudio", false),
            id != null && prefs.getBoolean("remoteUpdates", false), prefs.getBoolean("beta", false),
            prefs.getBoolean("overnight", false), internalUrl(prefs.getString("internalOrigin", null))?.origin,
            id != null && prefs.getBoolean("shareLocation", false), id != null && prefs.getBoolean("localAccess", false),
            id != null && prefs.getBoolean("dashboardCapture", false),
            id != null && prefs.getBoolean("remoteProtection", false) && ManagedDevice(app).isOwner(), reboot,
            if (waiting == null || id == null) emptySet()
            else ManagedGrant.entries.filterTo(mutableSetOf()) { it.name in waiting },
            id != null && prefs.getBoolean("manageApps", false) && ManagedDevice(app).isOwner(),
            prefs.getBoolean("localApps", false), prefs.getStringSet("phoneSensors", null).orEmpty())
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

    fun save(config: Configuration) {
        if (!installation.contains("configured")) installation.edit(commit = true) { putBoolean("configured", true) }
        prefs.edit {
            putString("address", config.dashboard.url)
            putString("internalOrigin", config.internalOrigin)
            putBoolean("shareLocation", config.shareLocation)
            putBoolean("localAccess", config.localAccess)
            putBoolean("dashboardCapture", config.capture)
            putBoolean("remoteProtection", config.remoteProtection)
            putBoolean("manageApps", config.manageApps)
            putBoolean("localApps", config.localApps)
            putBoolean("kiosk", installation.getBoolean("kiosk", config.display.kiosk))
            putBoolean("awake", config.display.keepAwake)
            putInt("brightness", config.display.brightness)
            putString("credential", config.credential)
            putString("network", config.network)
            putString("remote", config.remote)
            remove("webhook")
            putString("installId", config.installId?.takeUnless(::revoked))
            putBoolean("reports", config.reports)
            if (config.phoneSensors.isEmpty()) remove("phoneSensors")
            else putStringSet("phoneSensors", config.phoneSensors)
            putBoolean("commands", config.commands)
            putBoolean("remoteDisplay", config.remoteDisplay)
            putBoolean("remoteAudio", config.remoteAudio)
            putBoolean("remoteUpdates", config.display.kiosk && config.remoteUpdates)
            putBoolean("remoteReboot", config.remoteReboot)
            if (config.pending.isEmpty()) remove("pendingManaged")
            else putStringSet("pendingManaged", config.pending.mapTo(mutableSetOf()) { it.name })
            putBoolean("beta", config.beta)
            putBoolean("overnight", config.display.kiosk && config.overnight)
        }
    }
}
