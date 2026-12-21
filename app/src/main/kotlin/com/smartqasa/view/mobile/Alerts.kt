package com.smartqasa.view.mobile

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import com.smartqasa.view.Configuration
import com.smartqasa.view.MainActivity
import com.smartqasa.view.R
import com.smartqasa.view.SettingsStore
import com.smartqasa.view.kiosk.Levels
import com.smartqasa.view.kiosk.Sound
import org.json.JSONObject

internal enum class Notice { MESSAGE, RING, STOP, MAX_ALARM }

/** Ordinary notification data is text, never a link, intent, script or executable command. */
internal fun notice(event: JSONObject, messages: Boolean, finder: Boolean): Notice? {
    val message = event.opt("message") as? String ?: return null
    val data = event.optJSONObject("data")
    if (message == "view_maintenance" || message == CaptureRequest.MESSAGE || message.isBlank()) return null
    if (message == "command_volume_level") {
        // Support the existing two-message Android locator automation without general volume access.
        return Notice.MAX_ALARM.takeIf { finder && data?.optString("media_stream") == "alarm_stream" &&
            data.optString("command") == "100" && data.optString("ttl") == "0" &&
            data.optString("priority") == "high" }
    }
    if (message == "view_stop_ring") return Notice.STOP.takeIf { finder }
    if (message.startsWith("command_") || message == "clear_notification") return null
    if (message == "view_find_phone" || data?.optString("channel") == "alarm_stream")
        return Notice.RING.takeIf { finder }
    return Notice.MESSAGE.takeIf { messages }
}

internal class AlertOptions(private val context: Context) {
    private val prefs = context.getSharedPreferences("alerts", Context.MODE_PRIVATE)
    fun enabled(config: Configuration, key: String) = (key != "find" || config.deliveryEnabled) &&
        prefs.getString("origin", null) == config.dashboard.origin &&
        prefs.getString("registration", null) == config.webhook && config.webhook != null &&
        prefs.getBoolean(key, false)
    fun any(config: Configuration) = enabled(config, "messages") || enabled(config, "find")
    fun offerAfterLoad(config: Configuration) = prefs.edit { putString("offer", config.webhook) }
    fun takeOffer(config: Configuration): Boolean {
        if (config.webhook == null || config.webhook != prefs.getString("offer", null) ||
            config.credential.isNullOrBlank()) return false
        prefs.edit { remove("offer") }
        return !enabled(config, "messages")
    }

    /** The original foreground-only opt-in never authorizes controls or a locator. */
    fun localMessage(config: Configuration, event: JSONObject) {
        if (!config.foregroundTextOnly || !permitted() ||
            notice(event, enabled(config, "messages"), false) != Notice.MESSAGE) return
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel("messages",
            context.getString(R.string.notifications), NotificationManager.IMPORTANCE_DEFAULT))
        val message = event.optString("message").take(1800)
        val title = event.optString("title").take(100).ifBlank { context.getString(R.string.app_name) }
        val notification = Notification.Builder(context, "messages").setSmallIcon(R.drawable.ic_roof)
            .setContentTitle(title).setContentText(message).setStyle(Notification.BigTextStyle().bigText(message))
            .setContentIntent(PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE)).setAutoCancel(true).build()
        manager.notify(100 + (event.optString("hass_confirm_id").hashCode() and 0x3fffffff), notification)
    }
    /** A URL edit re-encrypts the same registration. Never transfer options across registrations. */
    fun rebindInternalUrl(previous: Configuration, updated: Configuration) {
        if (previous.dashboard.origin == updated.dashboard.origin && previous.webhook != updated.webhook &&
            updated.webhook != null && any(previous)) {
            prefs.edit { putString("registration", updated.webhook) }
        }
    }
    fun set(config: Configuration, key: String, active: Boolean) {
        val reset = prefs.getString("origin", null) != config.dashboard.origin ||
            prefs.getString("registration", null) != config.webhook
        prefs.edit {
            if (reset) clear()
            putString("origin", config.dashboard.origin)
            putString("registration", config.webhook)
            putBoolean(key, active)
        }
    }
    fun clear() = prefs.edit { clear() }
    fun permitted() = (Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(context,
        Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) &&
        context.getSystemService(NotificationManager::class.java).areNotificationsEnabled()
}

class AlertService : Service() {
    private val manager by lazy { getSystemService(NotificationManager::class.java) }
    private val options by lazy { AlertOptions(this) }
    private var lastRing = -60_000L
    private val recent = linkedSetOf<String>()
    private val network = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = Delivery.networkChanged(this@AlertService)
        override fun onLost(network: Network) = Delivery.networkChanged(this@AlertService)
    }

    override fun onCreate() {
        super.onCreate()
        getSystemService(ConnectivityManager::class.java)
            .registerDefaultNetworkCallback(network, Handler(Looper.getMainLooper()))
    }
    private fun action(name: String) = PendingIntent.getService(this, 0,
        Intent(this, AlertService::class.java).setAction(name), PendingIntent.FLAG_IMMUTABLE)
    private fun base(channel: String) = Notification.Builder(this, channel)
        .setSmallIcon(R.drawable.ic_roof).setVisibility(Notification.VISIBILITY_PRIVATE)
        .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE))

    private fun status(ready: Boolean) = base("connection")
        .setContentTitle(getString(R.string.app_name))
        .setContentText(getString(if (ready) R.string.alerts_live else R.string.alerts_wait))
        .setOnlyAlertOnce(true).setOngoing(true)
        .addAction(Notification.Action.Builder(null, getString(R.string.disconnect), action("disconnect")).build())
        .build()

    override fun onBind(intent: Intent?) = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val saved = SettingsStore(this).read()
        if (intent?.action == "stop_ring" || saved == null || !options.enabled(saved, "find")) manager.cancel(RING)
        if (intent?.action == "disconnect") options.clear()
        if (saved == null || !saved.deliveryEnabled || !options.any(saved) || !options.permitted()) {
            stopSelf()
            return START_NOT_STICKY
        }
        createChannels()
        startForeground(STATUS, status(false))
        Delivery.service(this)
        return START_NOT_STICKY
    }

    internal fun createChannels() {
        manager.createNotificationChannel(NotificationChannel("connection",
            getString(R.string.connect_alerts), NotificationManager.IMPORTANCE_LOW))
        manager.createNotificationChannel(NotificationChannel("messages",
            getString(R.string.notifications), NotificationManager.IMPORTANCE_DEFAULT))
        manager.createNotificationChannel(NotificationChannel("alarm_stream",
            getString(R.string.find_phone), NotificationManager.IMPORTANCE_HIGH).apply {
                setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM),
                    AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
            })
    }

    internal fun state(ready: Boolean) {
        if (options.permitted()) runCatching { manager.notify(STATUS, status(ready)) }
    }

    internal fun receive(config: Configuration, event: JSONObject) {
        if (!config.deliveryEnabled || !options.permitted()) return
        val type = notice(event, options.enabled(config, "messages"), options.enabled(config, "find")) ?: return
        val receipt = event.optString("hass_confirm_id")
        if (receipt.isNotEmpty()) {
            if (!recent.add(receipt)) return
            if (recent.size > 128) recent.remove(recent.first())
        }
        val now = SystemClock.elapsedRealtime()
        val title = event.optString("title").take(100).ifBlank { getString(R.string.app_name) }
        val text = event.optString("message").take(1800)
        when (type) {
            Notice.STOP -> manager.cancel(RING)
            Notice.MAX_ALARM -> if (now - lastRing >= 35_000 && audibleChannel())
                Levels(this).apply(Sound.ALARM, 100)
            Notice.RING -> {
                if (now - lastRing < 35_000 || !audibleChannel()) return
                lastRing = now
                Levels(this).apply(Sound.ALARM, 100)
                val signal = base("alarm_stream").setContentTitle(getString(R.string.find_phone))
                    .setContentText(if (text == "view_find_phone") title else text)
                    .setCategory(Notification.CATEGORY_ALARM).setTimeoutAfter(30_000)
                    .setAutoCancel(true)
                    .addAction(Notification.Action.Builder(null, getString(R.string.find_stop), action("stop_ring")).build())
                    .build()
                signal.flags = signal.flags or Notification.FLAG_INSISTENT
                manager.notify(RING, signal)
            }
            Notice.MESSAGE -> {
                val id = receipt.hashCode() and 0x3fffffff
                manager.notify(100 + id, base("messages").setContentTitle(title).setContentText(text)
                    .setStyle(Notification.BigTextStyle().bigText(text)).setAutoCancel(true).build())
            }
        }
    }

    private fun audibleChannel() = manager.getNotificationChannel("alarm_stream")?.let {
        it.importance >= NotificationManager.IMPORTANCE_DEFAULT && it.sound != null
    } == true

    override fun onDestroy() {
        getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(network)
        Delivery.service(null)
        manager.cancel(RING)
        super.onDestroy()
    }

    companion object {
        private const val STATUS = 11
        private const val RING = 12
        internal fun sync(context: Context, saved: Configuration) {
            val options = AlertOptions(context)
            val start = Intent(context, AlertService::class.java)
            if (!saved.deliveryEnabled) {
                context.stopService(start)
                Delivery.messagesChanged()
            } else if (options.any(saved) && options.permitted()) {
                runCatching { ContextCompat.startForegroundService(context, start) }
                    .onFailure { android.widget.Toast.makeText(context, R.string.notice_unavailable, android.widget.Toast.LENGTH_LONG).show() }
            } else context.stopService(start)
        }
    }
}
