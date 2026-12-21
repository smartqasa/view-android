package com.smartqasa.view.kiosk

import android.app.ActivityManager
import android.app.KeyguardManager
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.edit
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.smartqasa.view.R
import com.smartqasa.view.mobile.ViewAdmin

internal class Protection(private val activity: AppCompatActivity, private val refresh: () -> Unit) {
    val pin = KioskPin(activity)
    private val prefs = activity.getSharedPreferences("tablet", Context.MODE_PRIVATE)
    private val policy = activity.getSystemService(DevicePolicyManager::class.java)
    private val admin = ComponentName(activity, ViewAdmin::class.java)
    private val packageName = activity.packageName
    private val tasks = activity.getSystemService(ActivityManager::class.java)
    val locked get() = tasks.lockTaskModeState == ActivityManager.LOCK_TASK_MODE_LOCKED
    val recovery get() = prefs.getBoolean("recovery", false)
    private val owner get() = policy.isDeviceOwnerApp(packageName) && policy.isAdminActive(admin)
    private fun name(id: Int) = activity.getString(id)

    fun settings(page: DeviceSettings) = with(page) {
        val secured = pin.verifier.enabled
        section(R.string.safety)
        if (!locked) {
            row(if (secured) R.string.pin_replace else R.string.pin_new, id = R.id.pinSettings) { pin.enroll() }
            if (secured) row(R.string.pin_disable) {
                pin.authorize {
                    if (pin.verifier.clear()) {
                        prefs.edit { remove("managed") }
                        page.dismiss()
                    }
                    else activity.note(R.string.not_supported)
                }
            }
        }
        row(if (locked) R.string.lock_stop else R.string.lock_task) {
            if (locked) stop()
            else if (!secured) activity.note(R.string.lock_required)
            else if (!policy.isLockTaskPermitted(packageName) && !owner) activity.note(R.string.lock_denied)
            else activity.confirm(R.string.lock_task, R.string.lock_confirm, R.string.lock_start) {
                pin.authorize { start() }
            }
        }
        row(R.string.manage_apps) { allowlist() }
        if (owner) {
            val enabled = prefs.getBoolean("ownerRecovery", false)
            toggleRow(R.string.owner_recovery, enabled, detail = R.string.restart_summary) {
                activity.confirm(R.string.owner_recovery, R.string.owner_recovery_info,
                    if (enabled) R.string.disable_option else R.string.enable_option) {
                    prefs.edit { putBoolean("ownerRecovery", !enabled && owner) }
                    this@Protection.refresh()
                }
            }
        }
    }

    fun chooseRecovery() {
        activity.confirm(R.string.recovery, R.string.recovery_explain,
            if (recovery) R.string.disable_option else R.string.enable_option) {
            prefs.edit { putBoolean("recovery", !recovery) }
            refresh()
        }
    }

    fun resume() {
        if (prefs.getBoolean("managed", false) && pin.verifier.enabled && !locked) {
            if (policy.isLockTaskPermitted(packageName)) start()
            else prefs.edit { remove("managed") }
        }
    }

    private fun start() {
        if (!pin.verifier.enabled || tasks.lockTaskModeState != ActivityManager.LOCK_TASK_MODE_NONE ||
            activity.getSystemService(KeyguardManager::class.java).isDeviceLocked) {
            activity.note(R.string.lock_denied)
            return
        }
        val started = runCatching {
            if (owner && !policy.isLockTaskPermitted(packageName)) {
                val packages = policy.getLockTaskPackages(admin).toSet() + packageName
                policy.setLockTaskPackages(admin, packages.toTypedArray())
            }
            // Never substitute user-exitable screen pinning for a managed session.
            check(policy.isLockTaskPermitted(packageName))
            activity.startLockTask()
            locked
        }.getOrDefault(false)
        if (!started && tasks.lockTaskModeState == ActivityManager.LOCK_TASK_MODE_PINNED)
            runCatching { activity.stopLockTask() }
        prefs.edit { putBoolean("managed", started) }
        activity.note(if (started) R.string.lock_running else R.string.lock_denied)
    }

    private fun stop() {
        if (!prefs.getBoolean("managed", false)) return activity.note(R.string.lock_external)
        val stopped = runCatching { activity.stopLockTask(); !locked }.getOrDefault(false)
        if (stopped) prefs.edit { remove("managed") }
        activity.note(if (stopped) R.string.lock_inactive else R.string.lock_external)
    }

    /** Limit changes to launchable apps in this owner's lock-task policy. Never hide or uninstall apps. */
    private fun allowlist() {
        if (!owner) return activity.note(R.string.owner_only)
        if (locked) return activity.note(R.string.stop_first)
        if (!pin.verifier.enabled) return activity.note(R.string.lock_required)
        activity.confirm(R.string.manage_apps, R.string.manage_info, R.string.show_apps) {
            if (owner && !locked && pin.verifier.enabled) chooseApps()
        }
    }

    @Suppress("DEPRECATION")
    private fun chooseApps() {
        val packages = activity.packageManager
        val existing = policy.getLockTaskPackages(admin).toSet()
        val apps = packages.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .filter { it.activityInfo.packageName != packageName }
            .distinctBy { it.activityInfo.packageName }.sortedBy { it.loadLabel(packages).toString() }
        val selected = existing.toMutableSet()
        val rows = apps.map { it.loadLabel(packages).toString() + "\n" + it.activityInfo.packageName }.toTypedArray()
        MaterialAlertDialogBuilder(activity).setTitle(R.string.manage_apps)
            .setMultiChoiceItems(rows, BooleanArray(apps.size) { apps[it].activityInfo.packageName in existing }) {
                _, index, on ->
                val id = apps[index].activityInfo.packageName
                if (on) selected.add(id) else selected.remove(id)
            }.setNegativeButton(R.string.go_back, null)
            .setPositiveButton(R.string.apply_value) { _, _ ->
                pin.authorize {
                    val applied = runCatching {
                        check(owner && !locked && policy.getLockTaskPackages(admin).toSet() == existing)
                        selected.add(packageName)
                        policy.setLockTaskPackages(admin, selected.toTypedArray())
                        policy.getLockTaskPackages(admin).toSet() == selected
                    }.getOrDefault(false)
                    activity.note(if (applied) R.string.manage_applied else R.string.not_supported)
                }
            }.show().inControls(activity)
    }
}
