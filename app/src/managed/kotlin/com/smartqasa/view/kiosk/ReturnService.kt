package com.smartqasa.view.kiosk

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.smartqasa.view.R

/** Android defers SCREEN_OFF for cached activities. Run only while a protected guest is open. */
internal class ReturnService : Service() {
    private val timer = Handler(Looper.getMainLooper())
    private var until = 0L
    private val off = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_SCREEN_OFF) recover()
        }
    }

    override fun onCreate() {
        super.onCreate()
        val channel = NotificationChannel("app_return", getString(R.string.app_return_timer),
            NotificationManager.IMPORTANCE_LOW)
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        startForeground(218, Notification.Builder(this, channel.id)
            .setSmallIcon(R.drawable.ic_roof).setContentTitle(getString(R.string.app_name))
            .setContentText(getString(R.string.app_return_service)).setOngoing(true).build())
        ContextCompat.registerReceiver(this, off, IntentFilter(Intent.ACTION_SCREEN_OFF),
            ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        until = getSharedPreferences("tablet", MODE_PRIVATE).getLong("lease", 0L)
        val remaining = until - SystemClock.elapsedRealtime()
        timer.removeCallbacksAndMessages(null)
        if (remaining <= 0L || intent == null || !getSystemService(PowerManager::class.java).isInteractive) recover()
        else timer.postDelayed(::recover, remaining)
        return START_STICKY
    }

    private fun recover() {
        AppReturn.end(this, until, bringBack = true)
        stopSelf()
    }

    override fun onDestroy() {
        timer.removeCallbacksAndMessages(null)
        unregisterReceiver(off)
        AppReturn.end(this, until, bringBack = true)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?) = null
}
