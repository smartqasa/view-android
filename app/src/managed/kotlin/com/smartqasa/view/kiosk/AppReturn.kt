package com.smartqasa.view.kiosk

import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.PendingIntent
import android.app.admin.DevicePolicyManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import com.smartqasa.view.Product

/** A single guest at a time. Reconcile the journal even when Android killed the activity. */
@SuppressLint("UseKtx")
internal class AppReturn : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == TIMEOUT) end(context, intent.getLongExtra("lease", -1L), bringBack = true)
    }

    companion object {
        private const val TIMEOUT = "com.smartqasa.view.RETURN"
        private fun alarm(context: Context, lease: Long) = PendingIntent.getBroadcast(context, 218,
            Intent(context, AppReturn::class.java).setAction(TIMEOUT).putExtra("lease", lease),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

        fun begin(context: Context, lock: KioskLock, app: String, minutes: Int) {
            check(lock.active && lock.remoteReady && android.os.Build.VERSION.SDK_INT >= 30)
            val end = SystemClock.elapsedRealtime() + minutes * 60_000L
            val prefs = context.getSharedPreferences("tablet", Context.MODE_PRIVATE)
            check(!prefs.contains("guest") && prefs.edit().putString("guest", app).putLong("lease", end).commit())
            context.startForegroundService(Intent(context, ReturnService::class.java))
            val manager = context.getSystemService(AlarmManager::class.java)
            manager.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, end, alarm(context, end))
            val admin = ComponentName(context, "com.smartqasa.view.mobile.ViewAdmin")
            val dpc = context.getSystemService(DevicePolicyManager::class.java)
            check(lock.active)
            dpc.setLockTaskPackages(admin, arrayOf(context.packageName, app))
            check(dpc.getLockTaskPackages(admin).toSet() == setOf(context.packageName, app) &&
                dpc.isLockTaskPermitted(app) && lock.locked)
        }

        fun end(context: Context, lease: Long? = null, bringBack: Boolean = false) {
            if (!Product.managed) return
            val prefs = context.getSharedPreferences("tablet", Context.MODE_PRIVATE)
            val app = prefs.getString("guest", null) ?: return
            if (lease != null && lease != prefs.getLong("lease", 0)) return
            runCatching {
                val dpc = context.getSystemService(DevicePolicyManager::class.java)
                val admin = ComponentName(context, "com.smartqasa.view.mobile.ViewAdmin")
                if (dpc.isDeviceOwnerApp(context.packageName) && prefs.getBoolean("managed", false)) {
                    val allowed = dpc.getLockTaskPackages(admin).toSet()
                    // Remove only our own temporary entry. Preserve subsequent policy edits.
                    if (app in allowed && context.packageName in allowed) {
                        dpc.setLockTaskPackages(admin, (allowed - app).toTypedArray())
                        check(app !in dpc.getLockTaskPackages(admin))
                        if (bringBack && dpc.isLockTaskPermitted(context.packageName)) {
                            // A blocked Home task can otherwise sit above the original View task.
                            context.startActivity(Intent(context, com.smartqasa.view.MainActivity::class.java)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP))
                        }
                    }
                }
                check(prefs.edit().remove("guest").remove("lease").commit())
                context.getSystemService(AlarmManager::class.java).cancel(alarm(context, 0))
                context.stopService(Intent(context, ReturnService::class.java))
            }
        }
    }
}
