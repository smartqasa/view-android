package com.smartqasa.view.kiosk

import android.app.role.RoleManager
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Intent
import android.content.pm.ApplicationInfo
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
    private val stopManagedStartup: () -> Unit,
) {
    private val alias get() = ComponentName(activity, activity.packageName + ".Home")
    private val packages get() = activity.packageManager
    private var choosing = false
    private var stopOnChange = false
    private val picker = activity.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        // Home settings can return RESULT_CANCELED even after a successful change.
        choosing = false
        if (!isCurrent()) {
            offer(false)
            if (stopOnChange) stopManagedStartup()
        }
        stopOnChange = false
    }

    fun restore(state: Bundle?, kiosk: Boolean) {
        choosing = state?.getBoolean("choosingHome") == true
        stopOnChange = choosing && state?.getBoolean("stopOnHomeChange") == true
        if (!kiosk || (!choosing && offered && !isCurrent())) offer(false)
    }

    fun save(state: Bundle) {
        state.putBoolean("choosingHome", choosing)
        state.putBoolean("stopOnHomeChange", stopOnChange)
    }

    val offered: Boolean
        get() = com.smartqasa.view.Product.kiosk && packages.getComponentEnabledSetting(alias) == PackageManager.COMPONENT_ENABLED_STATE_ENABLED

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
        if (!com.smartqasa.view.Product.kiosk) return false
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

    /** A plain Home intent would immediately reopen View on a dedicated tablet. */
    internal fun exit(): Boolean {
        if (isCurrent()) {
            val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val launchers = packages.queryIntentActivities(home, PackageManager.MATCH_DEFAULT_ONLY)
                .map { it.activityInfo }
                .filter { it.packageName != activity.packageName && it.enabled && it.exported &&
                    it.applicationInfo.enabled && (it.permission == null ||
                        activity.checkSelfPermission(it.permission) == PackageManager.PERMISSION_GRANTED) }
                .sortedByDescending { it.applicationInfo.flags and ApplicationInfo.FLAG_SYSTEM != 0 }
            val opened = launchers.any { launcher ->
                launchOnce(Intent(home).setClassName(launcher.packageName, launcher.name))
            }
            if (!opened && !launchOnce(Intent(Settings.ACTION_HOME_SETTINGS)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))) return false
        }
        activity.finishAndRemoveTask()
        return true
    }

    private fun launchOnce(intent: Intent): Boolean = try {
        activity.startActivity(intent)
        true
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    }

    fun choose(stopStartup: Boolean = false) {
        val current = isCurrent()
        stopOnChange = stopStartup && current
        if (current) {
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

    private fun openSettings() {
        if (launch(Intent(Settings.ACTION_HOME_SETTINGS)) ||
            launch(Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS))) return
        choosing = false
        if (!isCurrent()) {
            offer(false)
            Toast.makeText(activity, R.string.home_unavailable, Toast.LENGTH_LONG).show()
            return
        }
        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.change_home)
            .setMessage(R.string.home_fallback)
            .setPositiveButton(R.string.stop_home) { _, _ ->
                if (offer(false) && stopOnChange) stopManagedStartup()
                stopOnChange = false
            }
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
