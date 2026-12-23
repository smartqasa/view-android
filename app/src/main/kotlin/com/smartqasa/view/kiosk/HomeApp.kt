package com.smartqasa.view.kiosk

import android.app.admin.DevicePolicyManager
import android.app.role.RoleManager
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.edit
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.smartqasa.view.R
import com.smartqasa.view.mobile.ManagedDevice
import kotlinx.coroutines.delay

/** Play uses Android's chooser. An enrolled tablet can also set a persistent Home preference. */
class HomeApp(
    private val activity: AppCompatActivity,
    private val stopManagedStartup: () -> Unit,
) {
    private val alias get() = ComponentName(activity, activity.packageName + ".Home")
    private val packages get() = activity.packageManager
    private val prefs get() = activity.getSharedPreferences("tablet", 0)
    private val admin get() = ComponentName(activity, "com.smartqasa.view.mobile.ViewAdmin")
    private val owner get() = ManagedDevice(activity).isOwner()
    internal var useOnProtection: Boolean
        get() = owner && prefs.getBoolean("homeOnProtection", true)
        set(value) { if (owner) prefs.edit { putBoolean("homeOnProtection", value) } }
    internal val managedHome get() = owner && prefs.getBoolean("managedHome", false)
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
        if (!managedHome && (!kiosk || (!choosing && offered && !isCurrent()))) offer(false)
    }

    fun save(state: Bundle) {
        state.putBoolean("choosingHome", choosing)
        state.putBoolean("stopOnHomeChange", stopOnChange)
    }

    val offered: Boolean
        get() = com.smartqasa.view.Product.kiosk && packages.getComponentEnabledSetting(alias) == PackageManager.COMPONENT_ENABLED_STATE_ENABLED

    fun isCurrent(): Boolean {
        if (!offered) return false
        // A device-owner preference can override the user's underlying Home role.
        if (managedHome) return resolvesToView()
        if (Build.VERSION.SDK_INT >= 29) {
            val roles = activity.getSystemService(RoleManager::class.java)
            if (roles?.isRoleAvailable(RoleManager.ROLE_HOME) == true) {
                return roles.isRoleHeld(RoleManager.ROLE_HOME)
            }
        }
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        return home.resolveActivity(packages)?.packageName == activity.packageName
    }

    private fun resolvesToView(): Boolean {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val actual = packages.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo
        return actual?.packageName == alias.packageName && actual.name == alias.className
    }

    /** Only called after a local, confirmed transition to verified Android lock task. */
    internal suspend fun makeManagedHome(): Boolean {
        if (!useOnProtection) return false
        if (isCurrent()) return true
        val previouslyOffered = offered
        if (!offer(true)) return false
        var verified = false
        try {
            val filter = IntentFilter(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_HOME)
                addCategory(Intent.CATEGORY_DEFAULT)
            }
            activity.getSystemService(DevicePolicyManager::class.java)
                .addPersistentPreferredActivity(admin, filter, alias)
            prefs.edit { putBoolean("managedHome", true) }
            // Package resolution may lag the policy call. Check the actual Home intent.
            for (attempt in 0..10) {
                if (resolvesToView()) {
                    verified = true
                    return true
                }
                if (attempt < 10) delay(50)
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: RuntimeException) {
            // Keep verified kiosk protection even when Android refuses the Home change.
        } finally {
            if (!verified && releaseManagedHome() && !previouslyOffered && !isCurrent()) offer(false)
        }
        return false
    }

    /** Release only a preference installed by View, never on ordinary protection changes. */
    internal fun releaseManagedHome(): Boolean {
        if (!managedHome) return true
        return try {
            activity.getSystemService(DevicePolicyManager::class.java)
                .clearPackagePersistentPreferredActivities(admin, activity.packageName)
            prefs.edit { remove("managedHome") }
            true
        } catch (_: RuntimeException) {
            false
        }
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

    internal fun changeManagedHome(stopStartup: Boolean) {
        if (!releaseManagedHome()) {
            activity.note(R.string.home_release_failed)
            return
        }
        // Releasing policy may have already restored the system launcher. Open
        // the list of launchers, never a request to set View again.
        stopOnChange = stopStartup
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
