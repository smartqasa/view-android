package com.smartqasa.view.kiosk

import android.content.Context
import android.content.SharedPreferences
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.edit
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import com.smartqasa.view.R
import com.smartqasa.view.mobile.ManagedDevice

// Older installations used one switch for boot, app updates and crash recovery.
internal val SharedPreferences.startOnBoot: Boolean
    get() = getBoolean("startOnBoot", getBoolean("ownerRecovery", false))

internal class Protection(private val activity: AppCompatActivity,
    private val revokeRemote: () -> Unit = {}, private val refresh: () -> Unit) {
    val pin = KioskPin(activity)
    private val prefs = activity.getSharedPreferences("tablet", Context.MODE_PRIVATE)
    private val packageName = activity.packageName
    val lock = KioskLock(prefs, AndroidTabletPolicy(activity), packageName) { pin.verifier.enabled }
    val locked get() = lock.locked || lock.managed || lock.changing
    val recovery get() = prefs.getBoolean("recovery", false)
    private val owner get() = ManagedDevice(activity).isOwner()
    var startOnBoot: Boolean
        get() = prefs.startOnBoot
        set(value) {
            if (owner) prefs.edit { putBoolean("startOnBoot", value) }
        }

    // Seed these local choices only when completing setup for the first time.
    // On older tablets a missing key means recovery was off.
    fun initializeRecovery() {
        prefs.edit {
            if (!prefs.contains("recovery")) putBoolean("recovery", true)
            if (owner) {
                val recover = prefs.getBoolean("ownerRecovery", true)
                if (!prefs.contains("ownerRecovery")) putBoolean("ownerRecovery", recover)
                if (!prefs.contains("startOnBoot")) putBoolean("startOnBoot", recover)
            }
        }
    }

    fun settings(page: DeviceSettings, home: HomeApp) = with(page) {
        val secured = pin.verifier.enabled
        val release = lock.managed
        val external = lock.locked && !release
        val supported = lock.owned && !external && !lock.pinned
        val detail = when {
            lock.changing -> R.string.protection_checking
            external -> R.string.lock_external
            lock.pinned -> R.string.protection_pinned
            lock.legacyExit -> R.string.previous_session_detail
            !lock.owned -> R.string.lock_denied
            lock.active -> R.string.protection_enabled
            release -> R.string.protection_incomplete
            !secured -> R.string.lock_required
            else -> R.string.protection_disabled
        }
        val change = {
            val enable = !release
            val assignHome = enable && home.useOnProtection && !home.isCurrent()
            val title = if (enable) R.string.turn_protection_on else R.string.turn_protection_off
            val message = when {
                assignHome -> R.string.lock_confirm_home
                enable -> R.string.lock_confirm
                lock.legacyExit -> R.string.previous_session_detail
                else -> R.string.protection_stop_info
            }
            activity.confirm(title, message, if (enable) R.string.enable_option else R.string.disable_option) {
                // The kiosk drawer was unlocked on entry. A stale confirmation must
                // never authorize a transition after the drawer or activity closes.
                if (page.isShowing && activity.kioskDrawer === page && !pin.showing &&
                    activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
                    !activity.isFinishing && !activity.isDestroyed && pin.verifier.enabled &&
                    lock.managed == release && !lock.changing) {
                    activity.lifecycleScope.launch {
                        val result = lock.set(enable)
                        if (!result) activity.note(R.string.protection_failed)
                        else if (assignHome && lock.active && !home.makeManagedHome())
                            activity.note(R.string.managed_home_failed)
                        if (page.isShowing) page.refresh()
                        this@Protection.refresh()
                    }
                }
            }
        }
        if (lock.legacyExit && !lock.changing && secured) {
            row(R.string.previous_session, detail = detail) { change() }
        } else {
            toggleRow(R.string.lock_task, lock.active, R.id.kioskProtection, detail,
                enabled = supported && !lock.changing && secured) { change() }
        }
        section(R.string.safety)
        if (!locked) {
            row(if (secured) R.string.pin_replace else R.string.pin_new, id = R.id.pinSettings) { pin.enroll { revokeRemote() } }
            if (secured) row(R.string.pin_disable) {
                pin.authorize {
                    if (pin.verifier.clear()) {
                        revokeRemote()
                        prefs.edit { remove("managed") }
                        page.dismiss()
                    }
                    else activity.note(R.string.not_supported)
                }
            }
        }
        if (owner) {
            val enabled = prefs.getBoolean("ownerRecovery", false)
            toggleRow(R.string.owner_recovery, enabled, R.id.restartRecovery, R.string.restart_summary) {
                activity.confirm(R.string.owner_recovery, R.string.owner_recovery_info,
                    if (enabled) R.string.disable_option else R.string.enable_option) {
                    prefs.edit {
                        // Freeze the old boot choice before changing the shared legacy key.
                        if (!prefs.contains("startOnBoot")) putBoolean("startOnBoot", enabled)
                        putBoolean("ownerRecovery", !enabled && owner)
                    }
                    page.refresh()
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
        if (!lock.managed || lock.changing || lock.legacyExit) return
        activity.lifecycleScope.launch {
            if (!lock.resume() && lock.managed) activity.note(R.string.protection_failed)
            refresh()
        }
    }
}
