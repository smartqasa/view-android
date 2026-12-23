package com.smartqasa.view.mobile

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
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

internal enum class Notice { MESSAGE, RING, STOP }

/** Ordinary notification data is text, never a link, intent, script or executable command. */
internal fun notice(event: JSONObject, messages: Boolean, finder: Boolean): Notice? {
    val message = event.opt("message") as? String ?: return null
    if (message.isBlank()) return null
    return when (event.opt("kind")) {
        "notification" -> Notice.MESSAGE.takeIf { messages }
        "command" -> when (message) {
            "view_find_phone" -> Notice.RING.takeIf { finder }
            "view_stop_ring" -> Notice.STOP.takeIf { finder }
            else -> null
        }
        else -> null
    }
}

internal class AlertOptions(private val context: Context) {
    private val prefs = context.getSharedPreferences("alerts", Context.MODE_PRIVATE)
    fun enabled(config: Configuration, key: String) = (key != "find" || config.deliveryEnabled) &&
        prefs.getString("origin", null) == config.dashboard.origin &&
        prefs.getString("registration", null) == config.installId && config.installId != null &&
        prefs.getBoolean(key, key == "images" || key == "actions")
    fun any(config: Configuration) = ConnectionPolicy.read(context, config) != ConnectionMode.NEVER &&
        (enabled(config, "messages") || enabled(config, "find") || background(config))
    fun background(config: Configuration) =
        TrackingState(context, config).remote || SensorPlan.read(context, config).background ||
        ConnectionPolicy.read(context, config).persistent
    fun offerAfterLoad(config: Configuration) = prefs.edit { putString("offer", config.installId) }

    /** The registration page already offered both choices. Ask Android once, after loading. */
    fun initialize(config: Configuration, messages: Boolean, finder: Boolean) {
        set(config, "messages", messages)
        set(config, "find", finder && config.deliveryEnabled)
        prefs.edit {
            remove("offer")
            if (messages || finder) putString("initialPermission", config.installId)
            else remove("initialPermission")
        }
    }

    fun takeInitialPermission(config: Configuration): Boolean {
        if (!config.registered || config.installId != prefs.getString("initialPermission", null) ||
            config.dashboard.origin != prefs.getString("origin", null)) return false
        prefs.edit { remove("initialPermission") }
        return any(config) || com.smartqasa.view.ManagedGrant.FINDER in config.pending
    }
    fun takeOffer(config: Configuration): Boolean {
        if (config.installId == null || config.installId != prefs.getString("offer", null) ||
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
    fun set(config: Configuration, key: String, active: Boolean) {
        val reset = prefs.getString("origin", null) != config.dashboard.origin ||
            prefs.getString("registration", null) != config.installId
        prefs.edit {
            if (reset) clear()
            putString("origin", config.dashboard.origin)
            putString("registration", config.installId)
            putBoolean(key, active)
            if (key == "messages" && !active) remove("speech")
        }
        if (reset || !active && key in setOf("messages", "actions", "images"))
            HomeNotifications.clear(context)
        if (!active && key == "speech") HomeNotifications.stopSpeech()
        if (reset || key == "find" && !active) AlertService.stopRing(context)
    }
    /** A later return to an old server must not restore a previous Finder grant. */
    fun retainFor(home: Configuration) {
        if (!prefs.contains("registration")) return
        if (home.registered && home.installId == prefs.getString("registration", null) &&
            home.dashboard.origin == prefs.getString("origin", null)) return
        val offer = home.registered && home.installId == prefs.getString("offer", null)
        prefs.edit {
            clear()
            if (offer) putString("offer", home.installId)
        }
        HomeNotifications.clear(context)
        AlertService.stopRing(context)
    }

    fun clear() {
        prefs.edit { clear() }
        HomeNotifications.clear(context)
        AlertService.stopRing(context)
    }

    fun audible() = context.getSystemService(NotificationManager::class.java)
        .getNotificationChannel("alarm_stream")?.let {
            it.importance >= NotificationManager.IMPORTANCE_DEFAULT && it.sound != null
        } == true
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
    private var watchingScreen = false
    private val screen = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = Delivery.networkChanged(this@AlertService)
    }

    private fun watchScreen(enabled: Boolean) {
        if (enabled == watchingScreen) return
        if (enabled) {
            val filter = IntentFilter(Intent.ACTION_SCREEN_ON).apply { addAction(Intent.ACTION_SCREEN_OFF) }
            ContextCompat.registerReceiver(this, screen, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        } else unregisterReceiver(screen)
        watchingScreen = enabled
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

    private fun status(ready: Boolean, waitingForWifi: Boolean = false) = base("connection")
        .setContentTitle(getString(R.string.app_name))
        .setContentText(getString(when {
            ready -> R.string.alerts_live
            waitingForWifi && watchingScreen -> R.string.alerts_wait_screen
            waitingForWifi -> R.string.alerts_wait_wifi
            else -> R.string.alerts_wait
        }))
        .setOnlyAlertOnce(true).setOngoing(true)
        .addAction(Notification.Action.Builder(null, getString(R.string.disconnect), action("disconnect")).build())
        .build()

    override fun onBind(intent: Intent?) = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val saved = SettingsStore(this).read()
        if (intent?.action == "stop_ring" || saved == null || !options.enabled(saved, "find")) manager.cancel(RING)
        if (intent?.action == "disconnect") {
            options.clear()
            if (saved != null) {
                ConnectionPolicy.allowCommands(this, saved, false)
                ConnectionPolicy.set(this, saved, ConnectionMode.AUTOMATIC)
                SensorPlan.set(this, saved, background = false)
                SensorScheduler.sync(this, saved)
                Delivery.sensorSettingsChanged()
                val s = TrackingState(this, saved)
                if (s.current) {
                    s.prefs.edit { remove("remote"); remove("recovery") }
                    Tracking.manual(s, false)
                }
            }
        }
        if (saved == null || !saved.deliveryEnabled || !options.any(saved) || !options.permitted()) {
            stopSelf()
            return START_NOT_STICKY
        }
        createChannels()
        val mode = ConnectionPolicy.read(this, saved)
        watchScreen(mode == ConnectionMode.SCREEN_ON)
        startForeground(STATUS, status(false))
        Delivery.service(this)
        return if (mode.persistent) START_STICKY else START_NOT_STICKY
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

    internal fun state(ready: Boolean, waitingForWifi: Boolean = false) {
        if (options.permitted()) runCatching { manager.notify(STATUS, status(ready, waitingForWifi)) }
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
            Notice.RING -> {
                if (now - lastRing < 35_000 || !options.audible()) return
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

    override fun onDestroy() {
        watchScreen(false)
        HomeNotifications.stopSpeech()
        getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(network)
        Delivery.service(null)
        manager.cancel(RING)
        super.onDestroy()
    }

    companion object {
        private const val STATUS = 11
        private const val RING = 12
        internal fun stopRing(context: Context) {
            context.getSystemService(NotificationManager::class.java).cancel(RING)
        }

        internal fun sync(context: Context, saved: Configuration) {
            ConnectionPolicy.retain(context, saved)
            DiagnosticHistory.retain(context, saved)
            SensorScheduler.sync(context, saved)
            val options = AlertOptions(context)
            if (!options.enabled(saved, "find") || !options.permitted()) stopRing(context)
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
