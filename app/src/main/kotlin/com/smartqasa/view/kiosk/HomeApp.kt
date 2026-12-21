package com.smartqasa.view.kiosk

import android.app.role.RoleManager
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.smartqasa.view.R

/** Android alone decides which launcher owns Home. Only an explicit kiosk action enables the alias. */
class HomeApp(
    private val activity: AppCompatActivity,
    private val exitToPhone: () -> Unit,
) {
    private val alias get() = ComponentName(activity, activity.packageName + ".Home")
    private val packages get() = activity.packageManager
    private var exiting = false
    private var choosing = false
    private val picker = activity.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        // Home settings can return RESULT_CANCELED even after a successful change.
        choosing = false
        val exitRequested = exiting
        exiting = false
        if (!isCurrent()) {
            if (offer(false) && exitRequested) exitToPhone()
        } else if (exitRequested) {
            Toast.makeText(activity, R.string.home_unchanged, Toast.LENGTH_LONG).show()
        }
    }

    fun restore(state: Bundle?, kiosk: Boolean) {
        choosing = state?.getBoolean("choosingHome") == true
        exiting = state?.getBoolean("leavingHome") == true
        if (!kiosk || (!choosing && offered && !isCurrent())) offer(false)
    }

    fun save(state: Bundle) {
        state.putBoolean("choosingHome", choosing)
        state.putBoolean("leavingHome", exiting)
    }

    val offered: Boolean
        get() = packages.getComponentEnabledSetting(alias) == PackageManager.COMPONENT_ENABLED_STATE_ENABLED

    fun isCurrent(): Boolean {
        if (!offered) return false
        if (Build.VERSION.SDK_INT >= 29) {
            val roles = activity.getSystemService(RoleManager::class.java)
            if (roles?.isRoleAvailable(RoleManager.ROLE_HOME) == true) {
                return roles.isRoleHeld(RoleManager.ROLE_HOME)
            }
        }
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        return home.resolveActivity(packages)?.packageName == activity.packageName
    }

    private fun offer(enable: Boolean): Boolean {
        if (offered == enable) return true
        val state = if (enable) PackageManager.COMPONENT_ENABLED_STATE_ENABLED
            else PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
        return try {
            packages.setComponentEnabledSetting(alias, state, PackageManager.DONT_KILL_APP)
            true
        } catch (_: SecurityException) {
            Toast.makeText(activity, R.string.home_unavailable, Toast.LENGTH_LONG).show()
            false
        }
    }

    fun choose() {
        if (isCurrent()) {
            openSettings()
            return
        }
        if (!offer(true)) return
        if (Build.VERSION.SDK_INT >= 29) {
            val roles = activity.getSystemService(RoleManager::class.java)
            if (roles?.isRoleAvailable(RoleManager.ROLE_HOME) == true &&
                launch(roles.createRequestRoleIntent(RoleManager.ROLE_HOME))) return
        }
        openSettings()
    }

    fun requestExit() {
        if (!isCurrent()) {
            if (offer(false)) exitToPhone()
            return
        }
        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.change_home)
            .setMessage(R.string.home_exit_help)
            .setPositiveButton(R.string.choose_home_app) { _, _ ->
                exiting = true
                openSettings()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show().inControls(activity)
    }

    private fun openSettings() {
        if (launch(Intent(Settings.ACTION_HOME_SETTINGS)) ||
            launch(Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS))) return
        choosing = false
        exiting = false
        if (!isCurrent()) {
            offer(false)
            Toast.makeText(activity, R.string.home_unavailable, Toast.LENGTH_LONG).show()
            return
        }
        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.change_home)
            .setMessage(R.string.home_fallback)
            .setPositiveButton(R.string.stop_home) { _, _ -> if (offer(false)) exitToPhone() }
            .setNegativeButton(android.R.string.cancel, null)
            .show().inControls(activity)
    }

    private fun launch(intent: Intent): Boolean = try {
        choosing = true
        picker.launch(intent)
        true
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    }
}
