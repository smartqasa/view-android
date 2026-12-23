package com.smartqasa.view.connection

import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.smartqasa.view.R
import com.smartqasa.view.kiosk.HomeApp
import com.smartqasa.view.kiosk.inControls

/** Hold the notification prompt until the dashboard, camera prompt and Home chooser settle. */
internal fun SetupState.offerKioskHome(
    activity: AppCompatActivity,
    home: HomeApp,
    ready: Boolean,
): Boolean {
    if (!homeOfferPending) return false
    if (!ready) return true
    homeOfferPending = false
    if (home.isCurrent()) return false
    MaterialAlertDialogBuilder(activity)
        .setTitle(R.string.use_home)
        .setMessage(R.string.kiosk_setup_home_info)
        .setNegativeButton(R.string.kiosk_setup_home_skip, null)
        .setPositiveButton(R.string.choose_home_app) { _, _ ->
            if (!activity.isFinishing && activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
                !home.isCurrent()) home.choose()
        }
        .show().inControls(activity)
    return true
}
