package com.smartqasa.view.connection

import android.os.Build
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.edit
import com.smartqasa.view.mobile.TrackingState
import com.smartqasa.view.Configuration
import com.smartqasa.view.ManagedGrant
import com.smartqasa.view.R
import com.smartqasa.view.SettingsStore
import com.smartqasa.view.core.HomeNetwork
import com.smartqasa.view.discovery.canReachLocalHomes
import com.smartqasa.view.updates.Updates

internal fun Page.initialOvernight(host: AppCompatActivity, draft: SetupState) {
    checkOption(R.id.setupOvernight, host.getString(R.string.update_overnight), draft.automaticUpdates)
        .setOnCheckedChangeListener { _, checked -> draft.automaticUpdates = checked }
    copy(host.getString(R.string.review_automatic))
}

internal fun reviewManagedAccess(activity: AppCompatActivity, draft: SetupState, home: Configuration,
    routes: HomeRoutes, complete: (Configuration) -> Unit) {
    val supported = Updates.supported(activity, home)
    val possible = ManagedGrant.entries.filterTo(mutableSetOf()) {
        when (it) {
            ManagedGrant.UPDATES, ManagedGrant.REBOOT -> supported
            ManagedGrant.APPS -> supported && com.smartqasa.view.apps.owner(activity)
            ManagedGrant.PROTECTION -> Build.VERSION.SDK_INT >= 28 && home.reports
            ManagedGrant.CAPTURE -> home.reports
            else -> true
        }
    }
    val page = Page(activity, R.string.review_access)
    page.copy(activity.getString(R.string.review_home, home.dashboard.origin))
    val endpoint = home.localHttp
    fun trustedHere() = endpoint != null && HomeNetwork.trusted(home.network) &&
        activity.canReachLocalHomes() && routes.currentFor(home.network) == home.network
    val offerLocal = trustedHere()
    if (offerLocal) {
        val network = when (home.network) {
            HomeNetwork.VPN -> activity.getString(R.string.home_vpn)
            HomeNetwork.ETHERNET -> activity.getString(R.string.home_ethernet)
            else -> if (HomeNetwork.isWired(home.network)) activity.getString(R.string.home_wired)
                else home.network.orEmpty().removePrefix(HomeNetwork.WIFI)
        }
        page.checkOption(R.id.localAccess, activity.getString(R.string.local_access), draft.allowLocalHttp)
            .setOnCheckedChangeListener { _, checked -> draft.allowLocalHttp = checked }
        page.copy(activity.getString(R.string.review_local_http, checkNotNull(endpoint).origin, network),
            R.color.warning)
    } else if (home.foregroundTextOnly) page.copy(activity.getString(R.string.initial_http))
    if (!home.reports) page.copy(activity.getString(R.string.admin_wait_status))
    val access = InitialAccess(activity, page, draft, possible)
    access.common(home.reports)
    val recovery = page.checkOption(R.id.deviceRecovery, "Device Recovery", false)
    page.copy("Allow this home to request a fresh location or timed Live Tracking, even when routine location sharing is off. Requires Android location permission.")
    if (Build.VERSION.SDK_INT >= 28)
        access.choice(ManagedGrant.PROTECTION, R.id.remoteProtection, R.string.remote_protection,
            if (home.reports) R.string.review_protection else R.string.remote_protection_status)
    if (supported) {
        access.choice(ManagedGrant.REBOOT, R.id.remoteReboot, R.string.remote_reboot, R.string.review_reboot)
        if (ManagedGrant.APPS in possible)
            access.choice(ManagedGrant.APPS, R.id.remoteApps, R.string.apk_remote, R.string.review_apps)
        access.choice(ManagedGrant.UPDATES, R.id.remoteUpdates, R.string.update_remote, R.string.review_updates)
        page.initialOvernight(activity, draft)
    }

    fun finish(allowRemote: Boolean) {
        if (draft.result !== home || !SettingsStore(activity).firstManagedSetup(home)) return
        val selected = if (allowRemote) draft.managedChoices.orEmpty().intersect(possible) else emptySet()
        // Bind the selected grants to this transport only after rechecking the network on Save.
        val local = home.copy(localAccess = allowRemote && offerLocal && draft.allowLocalHttp && trustedHere(),
            overnight = draft.automaticUpdates && supported && Updates.supported(activity, home))
        val saved = InitialAccess.apply(activity, local, selected, allowRemote && draft.messages)
        val tracking = TrackingState(activity, saved)
        if (allowRemote && recovery.isChecked && tracking.owner && saved.deliveryEnabled) {
            tracking.prefs.edit {
                if (!tracking.current) clear()
                putString("registration", tracking.registration)
                putBoolean("recovery", true)
            }
        }
        complete(saved)
    }
    page.action(R.id.next, R.string.review_save, true) { finish(true) }
    page.action(R.id.skipManaged, R.string.review_skip) { finish(false) }
}
