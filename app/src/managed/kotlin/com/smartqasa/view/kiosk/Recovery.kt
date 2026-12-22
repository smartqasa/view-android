package com.smartqasa.view.kiosk

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import com.smartqasa.view.MainActivity
import com.smartqasa.view.SettingsStore
import com.smartqasa.view.mobile.ManagedDevice
import com.smartqasa.view.updates.UpdateLog
import com.smartqasa.view.updates.Updates

/** Device-owner recovery only. Ordinary display devices use the system Home role after unlock. */
class RecoveryReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action !in setOf(Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED, CRASH)) return
        if (intent.action != CRASH) AppReturn.end(context)
        val updated = intent.action == Intent.ACTION_MY_PACKAGE_REPLACED &&
            UpdateLog(context).reconcile(System.currentTimeMillis())
        val saved = SettingsStore(context).read()
        if (intent.action != CRASH && saved != null) Updates.schedule(context, saved)
        val boot = intent.action == Intent.ACTION_BOOT_COMPLETED
        if (!(updated && saved != null && Updates.supported(context, saved)) && !allowed(context, boot)) return
        if (intent.action == CRASH) {
            val guard = context.getSharedPreferences("restart_guard", Context.MODE_PRIVATE)
            val previous = guard.getLong("previous", 0)
            val now = SystemClock.elapsedRealtime()
            if (now - previous in 0..599_999 && previous > 0) return
            if (!guard.edit().putLong("previous", now).commit()) return
        }
        runCatching {
            context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    companion object {
        private const val CRASH = "com.smartqasa.view.RECOVER"
        private fun allowed(context: Context, boot: Boolean = false): Boolean {
            val prefs = context.getSharedPreferences("tablet", Context.MODE_PRIVATE)
            val enabled = if (boot) prefs.startOnBoot else prefs.getBoolean("ownerRecovery", false)
            return enabled && ManagedDevice(context).isOwner() && SettingsStore(context).read()?.display?.kiosk == true
        }

        private var original: Thread.UncaughtExceptionHandler? = null
        private var handler: Thread.UncaughtExceptionHandler? = null

        fun watch(context: Context, visible: Boolean) {
            if (handler != null && Thread.getDefaultUncaughtExceptionHandler() === handler)
                Thread.setDefaultUncaughtExceptionHandler(original)
            handler = null
            val app = context.applicationContext
            if (!visible || !allowed(app)) return
            val next = Thread.getDefaultUncaughtExceptionHandler() ?: return
            original = next
            handler = Thread.UncaughtExceptionHandler { thread, error ->
                runCatching {
                    val intent = Intent(app, RecoveryReceiver::class.java).setAction(CRASH)
                    val pending = PendingIntent.getBroadcast(app, 0, intent, PendingIntent.FLAG_IMMUTABLE)
                    app.getSystemService(AlarmManager::class.java).set(
                        AlarmManager.ELAPSED_REALTIME, SystemClock.elapsedRealtime() + 15_000L, pending)
                }
                next.uncaughtException(thread, error)
            }
            Thread.setDefaultUncaughtExceptionHandler(handler)
        }
    }
}
