package com.smartqasa.view.kiosk

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.app.KeyguardManager
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.SharedPreferences
import android.os.Build
import androidx.appcompat.app.AppCompatActivity
import com.smartqasa.view.Product
import kotlinx.coroutines.delay

/** Only the local Device Owner may temporarily narrow its own lock-task policy. */
internal interface TabletPolicy {
    val owner: Boolean
    val unlocked: Boolean
    val mode: Int
    val allowed: Boolean
    var packages: Set<String>
    var features: Int
    fun start()
    fun stop()
}

internal class AndroidTabletPolicy(private val activity: AppCompatActivity) : TabletPolicy {
    private val admin = ComponentName(activity, "com.smartqasa.view.mobile.ViewAdmin")
    private val policy = activity.getSystemService(DevicePolicyManager::class.java)
    private val tasks = activity.getSystemService(ActivityManager::class.java)
    override val owner get() = Product.managed && Build.VERSION.SDK_INT >= 28 &&
        policy.isDeviceOwnerApp(activity.packageName) && policy.isAdminActive(admin)
    override val unlocked get() = !activity.getSystemService(KeyguardManager::class.java).isDeviceLocked
    override val mode get() = tasks.lockTaskModeState
    override val allowed get() = policy.isLockTaskPermitted(activity.packageName)
    override var packages: Set<String>
        get() = policy.getLockTaskPackages(admin).toSet()
        set(value) = policy.setLockTaskPackages(admin, value.toTypedArray())
    override var features: Int
        get() = if (Build.VERSION.SDK_INT >= 28) policy.getLockTaskFeatures(admin) else error("Unsupported")
        set(value) {
            if (Build.VERSION.SDK_INT >= 28) policy.setLockTaskFeatures(admin, value)
            else error("Unsupported")
        }
    override fun start() = activity.startLockTask()
    override fun stop() = activity.stopLockTask()
}

/**
 * Journal the previous policy before the first change. Android can publish LOCKED or NONE
 * after the corresponding Activity call returns, including while the activity is restarting.
 */
@SuppressLint("UseKtx") // The journal must commit synchronously and verify the result.
internal class KioskLock(
    private val prefs: SharedPreferences,
    private val policy: TabletPolicy,
    packageName: String,
    private val pinSet: () -> Boolean,
) {
    private val onlyView = setOf(packageName)
    private val restricted = if (Build.VERSION.SDK_INT >= 30)
        DevicePolicyManager.LOCK_TASK_FEATURE_BLOCK_ACTIVITY_START_IN_TASK
    else 0
    val locked get() = policy.mode == ActivityManager.LOCK_TASK_MODE_LOCKED
    val pinned get() = policy.mode == ActivityManager.LOCK_TASK_MODE_PINNED
    val managed get() = prefs.getBoolean("managed", false)
    private val restoring get() = prefs.getBoolean("releasing", false)
    val owned get() = policy.owner
    // Before the product split, View could start a permitted task on an ordinary
    // install and recorded 'managed' only after observing LOCKED. Preserve a
    // PIN-authorized local exit, without enrolling, restarting or editing policy.
    val legacyExit get() = !owned && managed && !prefs.contains("lockFeatures") && !pinned
    val active get() = managed && locked && owned && pinSet() && runCatching {
        policy.allowed && policy.features == restricted && policy.packages == onlyView
    }.getOrDefault(false)
    val remoteReady get() = !changing && policy.unlocked && available
    val available get() = owned && pinSet() && !pinned && !restoring && if (locked) active else !managed
    var changing = false
        private set

    private fun restrict() {
        check(owned)
        if (!prefs.contains("lockFeatures")) {
            check(prefs.edit().putInt("lockFeatures", policy.features)
                .putStringSet("lockPackages", policy.packages).putBoolean("managed", true).commit())
        }
        if (policy.features != restricted) policy.features = restricted
        if (policy.packages != onlyView) policy.packages = onlyView
        check(policy.allowed && policy.features == restricted && policy.packages == onlyView)
    }

    private fun restore() {
        check(policy.mode == ActivityManager.LOCK_TASK_MODE_NONE)
        if (prefs.contains("lockFeatures")) {
            check(owned)
            // Do not overwrite new policies set while this session was active.
            val before = checkNotNull(prefs.getStringSet("lockPackages", null))
            if (policy.packages == onlyView && before != onlyView) policy.packages = before
            val flags = prefs.getInt("lockFeatures", 0)
            if (policy.features == restricted && flags != restricted) policy.features = flags
        }
        check(prefs.edit().remove("lockFeatures").remove("lockPackages")
            .remove("managed").remove("releasing").commit())
    }

    private suspend fun awaitMode(expected: Int): Boolean {
        repeat(40) {
            if (policy.mode == expected) return true
            delay(50)
        }
        return policy.mode == expected
    }

    /** Leave our own task from unlocked settings. Keep the journal so resume() re-enters protection. */
    suspend fun pauseForExit(): Boolean {
        if (changing || pinned) return false
        if (!managed) return !locked
        if (!active || !policy.unlocked || restoring) return false
        changing = true
        try {
            policy.stop()
            return awaitMode(ActivityManager.LOCK_TASK_MODE_NONE)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: RuntimeException) {
            return false
        } finally {
            changing = false
        }
    }

    /** Each caller must first authorize the operation for the current Kiosk and user. */
    suspend fun set(enabled: Boolean): Boolean {
        if (changing || pinned || !pinSet() || !policy.unlocked || locked && !managed) return false
        if (enabled && active || !enabled && !locked && !managed) return true
        if (!owned && (enabled || !legacyExit)) return false
        changing = true
        try {
            if (!enabled) {
                check(prefs.edit().putBoolean("releasing", true).commit())
                if (locked) policy.stop()
                if (!awaitMode(ActivityManager.LOCK_TASK_MODE_NONE)) {
                    prefs.edit().remove("releasing").apply()
                    return false
                }
                restore()
                return true
            }
            if (restoring) return false
            restrict()
            if (!locked) {
                check(policy.mode == ActivityManager.LOCK_TASK_MODE_NONE && policy.allowed)
                policy.start()
            }
            if (awaitMode(ActivityManager.LOCK_TASK_MODE_LOCKED)) return active
            // A pinning prompt is never a substitute for a verified managed session.
            if (pinned) policy.stop()
            if (awaitMode(ActivityManager.LOCK_TASK_MODE_NONE)) restore()
            return false
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: RuntimeException) {
            if (managed && !locked && !pinned) runCatching { restore() }
            return false
        } finally {
            changing = false
        }
    }

    suspend fun resume(): Boolean {
        if (!managed || changing || !policy.unlocked || pinned || legacyExit) return false
        if (restoring && !locked) {
            runCatching { restore() }
            return false
        }
        if (restoring) prefs.edit().remove("releasing").apply()
        // A newer decision by another administrator takes precedence. Only the
        // pre-journal builds need hardening while an existing task is active.
        if (locked && prefs.contains("lockFeatures")) return active
        return set(true)
    }
}
