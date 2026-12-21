package com.smartqasa.view.connection

import android.os.Build
import androidx.appcompat.app.AppCompatActivity
import com.smartqasa.view.Configuration
import com.smartqasa.view.ManagedGrant
import com.smartqasa.view.R
import com.smartqasa.view.SettingsStore
import com.smartqasa.view.updates.Updates

internal fun Page.initialOvernight(host: AppCompatActivity, draft: SetupState) {
    checkOption(R.id.setupOvernight, host.getString(R.string.update_overnight), draft.automaticUpdates)
        .setOnCheckedChangeListener { _, checked -> draft.automaticUpdates = checked }
    copy(host.getString(R.string.review_automatic))
}

internal fun reviewManagedAccess(activity: AppCompatActivity, draft: SetupState, home: Configuration,
    complete: (Configuration) -> Unit) {
    val supported = Updates.supported(activity, home)
    val possible = ManagedGrant.entries.filterTo(mutableSetOf()) {
        when (it) {
            ManagedGrant.UPDATES, ManagedGrant.REBOOT, ManagedGrant.APPS -> supported
            ManagedGrant.PROTECTION -> Build.VERSION.SDK_INT >= 28 && home.reports
            ManagedGrant.CAPTURE -> home.reports
            else -> true
        }
    }
    val page = Page(activity, R.string.review_access)
    page.copy(activity.getString(R.string.review_home, home.dashboard.origin))
    if (home.foregroundTextOnly) page.copy(activity.getString(R.string.initial_http))
    if (!home.reports) page.copy(activity.getString(R.string.admin_wait_status))
    val access = InitialAccess(activity, page, draft, possible)
    access.common(home.reports)
    if (Build.VERSION.SDK_INT >= 28)
        access.choice(ManagedGrant.PROTECTION, R.id.remoteProtection, R.string.remote_protection,
            if (home.reports) R.string.review_protection else R.string.remote_protection_status)
    if (supported) {
        access.choice(ManagedGrant.REBOOT, R.id.remoteReboot, R.string.remote_reboot, R.string.review_reboot)
        access.choice(ManagedGrant.APPS, R.id.remoteApps, R.string.apk_remote, R.string.review_apps)
        access.choice(ManagedGrant.UPDATES, R.id.remoteUpdates, R.string.update_remote, R.string.review_updates)
        page.initialOvernight(activity, draft)
    }

    fun finish(allowRemote: Boolean) {
        if (draft.result !== home || !SettingsStore(activity).firstManagedSetup(home)) return
        val selected = if (allowRemote) draft.managedChoices.orEmpty().intersect(possible) else emptySet()
        val local = home.copy(overnight = draft.automaticUpdates && supported && Updates.supported(activity, home))
        complete(InitialAccess.apply(activity, local, selected, allowRemote && draft.messages))
    }
    page.action(R.id.next, R.string.review_save, true) { finish(true) }
    page.action(R.id.skipManaged, R.string.review_skip) { finish(false) }
}
