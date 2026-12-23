package com.smartqasa.view.sensors

import android.app.ActivityManager
import android.app.ActivityManager.RunningAppProcessInfo
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.ComponentName
import android.content.Context
import android.media.session.MediaSessionManager
import android.net.TrafficStats
import android.os.Build
import android.os.Process
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.smartqasa.view.SettingsStore
import kotlin.math.round

/** Android binds this service after notification access is granted. Never store or inspect message bodies. */
class DeviceNotifications : NotificationListenerService() {
    override fun onListenerConnected() { connected = this }
    override fun onListenerDisconnected() { if (connected === this) connected = null }
    override fun onDestroy() {
        if (connected === this) connected = null
        super.onDestroy()
    }

    override fun onNotificationRemoved(event: StatusBarNotification) {
        val window = DeviceSensors.visible ?: return
        if (!window.wantsRemoval) return
        val current = SettingsStore(this).read() ?: return
        if (current.registered && current.reports && "phone_last_removed_notification" in current.phoneSensors &&
            DeviceSensors.granted(this, "phone_last_removed_notification")) {
            window.removed(event.packageName)
        }
    }

    internal companion object {
        @Volatile var connected: DeviceNotifications? = null
            private set
    }
}

internal class AppReadings(private val context: Context, private val window: SensorWindow?) {
    private val usage by lazy { context.getSystemService(UsageStatsManager::class.java) }
    private val notifications by lazy { DeviceNotifications.connected?.activeNotifications }

    fun value(key: String): Any? = when (key) {
        "phone_last_used_app" -> previousApp()
        "phone_active_notification_count" -> notifications?.size
        "phone_last_notification" -> notifications?.maxByOrNull { it.postTime }?.packageName
        "phone_last_removed_notification" -> window?.lastRemoved
        "phone_media_session" -> context.getSystemService(MediaSessionManager::class.java)
            .getActiveSessions(ComponentName(context, DeviceNotifications::class.java)).firstOrNull()?.packageName
        "phone_app_importance" -> when (RunningAppProcessInfo().also { ActivityManager.getMyMemoryState(it) }.importance) {
            RunningAppProcessInfo.IMPORTANCE_FOREGROUND -> "foreground"
            RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE -> "foreground_service"
            RunningAppProcessInfo.IMPORTANCE_VISIBLE -> "visible"
            RunningAppProcessInfo.IMPORTANCE_PERCEPTIBLE -> "perceptible"
            RunningAppProcessInfo.IMPORTANCE_SERVICE -> "service"
            RunningAppProcessInfo.IMPORTANCE_CACHED -> "cached"
            RunningAppProcessInfo.IMPORTANCE_TOP_SLEEPING -> "top_sleeping"
            RunningAppProcessInfo.IMPORTANCE_CANT_SAVE_STATE -> "cant_save_state"
            RunningAppProcessInfo.IMPORTANCE_GONE -> "gone"
            else -> null
        }
        "phone_app_inactive" -> usage.isAppInactive(context.packageName)
        "phone_app_memory" -> Runtime.getRuntime().let { round((it.totalMemory() - it.freeMemory()) / 1e4) / 100.0 }
        "phone_app_standby_bucket" -> if (Build.VERSION.SDK_INT >= 28) when (usage.appStandbyBucket) {
            UsageStatsManager.STANDBY_BUCKET_ACTIVE -> "active"
            UsageStatsManager.STANDBY_BUCKET_FREQUENT -> "frequent"
            UsageStatsManager.STANDBY_BUCKET_RARE -> "rare"
            UsageStatsManager.STANDBY_BUCKET_RESTRICTED -> "restricted"
            UsageStatsManager.STANDBY_BUCKET_WORKING_SET -> "working_set"
            else -> null
        } else null
        "phone_app_rx_gb" -> gigabytes(TrafficStats.getUidRxBytes(Process.myUid()))
        "phone_app_tx_gb" -> gigabytes(TrafficStats.getUidTxBytes(Process.myUid()))
        "phone_last_update_trigger" -> "foreground_report"
        else -> null
    }

    /** Only the package name immediately preceding View. No event history is kept. */
    @Suppress("DEPRECATION")
    private fun previousApp(): String? {
        val now = System.currentTimeMillis()
        val events = usage.queryEvents(now - 86_400_000L, now) ?: return null
        val event = UsageEvents.Event()
        var previous: String? = null
        while (events.getNextEvent(event)) {
            if (event.eventType == UsageEvents.Event.MOVE_TO_FOREGROUND && event.packageName != context.packageName)
                previous = event.packageName
        }
        return previous
    }
}

internal fun gigabytes(bytes: Long) = bytes.takeIf { it >= 0 }?.let { round(it / 1e4) / 1e5 }
