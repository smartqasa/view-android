package com.smartqasa.view.connection

import androidx.appcompat.app.AppCompatActivity
import com.smartqasa.view.Configuration
import com.smartqasa.view.ManagedGrant
import com.smartqasa.view.R
import com.smartqasa.view.SettingsStore
import com.smartqasa.view.mobile.AlertOptions
import com.smartqasa.view.updates.Updates

internal fun reviewManagedAccess(activity: AppCompatActivity, draft: SetupState, home: Configuration,
    complete: (Configuration) -> Unit) {
    val possible = ManagedGrant.entries.filterTo(mutableSetOf()) {
        when (it) {
            ManagedGrant.UPDATES, ManagedGrant.REBOOT -> Updates.supported(activity, home)
            ManagedGrant.CAPTURE -> home.reports
            else -> true
        }
    }
    draft.managedChoices = draft.managedChoices?.intersect(possible) ?: possible
    val page = Page(activity, R.string.review_access)
    page.copy(activity.getString(R.string.review_home, home.dashboard.origin))
    if (home.foregroundTextOnly) page.copy(activity.getString(R.string.review_http))
    if (!home.reports) page.copy(activity.getString(R.string.admin_wait_status))
    fun choice(grant: ManagedGrant, id: Int, label: Int, explanation: Int) {
        val available = grant in possible
        page.checkOption(id, activity.getString(label), available && grant in draft.managedChoices.orEmpty()).apply {
            isEnabled = available
            setOnCheckedChangeListener { _, checked ->
                val current = draft.managedChoices.orEmpty()
                draft.managedChoices = if (checked) current + grant else current - grant
            }
        }
        page.copy(activity.getString(explanation)).apply {
            gravity = android.view.Gravity.START
            textSize = 15f
        }
    }
    if (ManagedGrant.UPDATES in possible)
        choice(ManagedGrant.UPDATES, R.id.remoteUpdates, R.string.update_remote, R.string.review_updates)
    choice(ManagedGrant.MAINTENANCE, R.id.maintenance, R.string.maintenance, R.string.review_maintenance)
    if (ManagedGrant.REBOOT in possible)
        choice(ManagedGrant.REBOOT, R.id.remoteReboot, R.string.remote_reboot, R.string.review_reboot)
    choice(ManagedGrant.FINDER, R.id.findPhone, R.string.find_phone, R.string.review_finder)
    choice(ManagedGrant.CAPTURE, R.id.dashboardCapture, R.string.dashboard_capture,
        if (home.reports) R.string.review_capture else R.string.review_status_off)

    fun finish(selected: Set<ManagedGrant>) {
        if (draft.result !== home || !SettingsStore(activity).firstManagedSetup(home)) return
        val choices = selected.intersect(possible)
        val saved = home.withManagedChoices(choices)
        if (saved.deliveryEnabled && ManagedGrant.FINDER in choices) {
            AlertOptions(activity).apply {
                set(saved, "find", true)
                offerAfterLoad(saved)
            }
        }
        complete(saved)
    }
    page.action(R.id.next, R.string.review_save, true) { finish(draft.managedChoices.orEmpty()) }
    page.action(R.id.skipManaged, R.string.review_skip) { finish(emptySet()) }
}
