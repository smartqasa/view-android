package com.smartqasa.view.mobile

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.core.location.LocationManagerCompat
import com.smartqasa.view.Configuration
import com.smartqasa.view.MainActivity
import com.smartqasa.view.PersonalLocation
import com.smartqasa.view.Product
import com.smartqasa.view.SettingsStore
import kotlinx.coroutines.*
import org.json.JSONObject
import java.time.Instant

/** One process-local session. Process death or reboot can only shorten a manual session. */
internal object Tracking {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var session: String? = null
    private var until = 0L
    // A Companion override lasts only until the automatic triggers agree with it.
    // An explicit View Live Tracking session is independent of those triggers.
    private var forced: Boolean? = null
    private var expiry: Job? = null
    @Volatile private var running: Pair<String, List<String>>? = null
    private var requested: Pair<List<String>, Int>? = null
    private var registered: String? = null

    fun active(state: TrackingState) =
        running?.takeIf { state.authorized && it.first == state.registration }?.second.orEmpty()

    fun sync(context: Context, home: Configuration, force: Boolean = false) {
        val app = context.applicationContext
        scope.launch {
            val live = SettingsStore(app).read()
            if (live == null || !live.registered) {
                cancel(app)
                val prefs = app.getSharedPreferences("location_settings", Context.MODE_PRIVATE)
                if (prefs.contains("registration") && live?.installId == null) {
                    prefs.edit { clear() }
                    app.deleteDatabase("location-history.db")
                }
                return@launch
            }
            if (!home.sameDelivery(live)) return@launch
            val s = TrackingState(app, live)
            val changed = !s.current
            if (changed) {
                cancel(app)
                app.deleteDatabase("location-history.db")
                s.prefs.edit { clear(); putString("registration", s.registration) }
            }
            if (!s.regular && s.prefs.getBoolean("sharing", false)) {
                s.prefs.edit {
                    remove("remote"); remove("places"); remove("member"); remove("inside")
                    remove("zoneTriggers"); remove("devices"); remove("automatic")
                }
                until = 0
            }
            if (s.regular != s.flag("sharing")) s.prefs.edit { putBoolean("sharing", s.regular) }
            if (!s.authorized || (forced != null && !s.remote)) endOverride()
            val profile = listOf(s.registration, s.regular, s.precise, LocationSharing.background(app),
                s.flag("background", true), s.zonesEnabled, s.flag("automatic"), s.range,
                s.ids("zoneTriggers"), s.ids("devices"), s.prefs.getString("places", null)).toString()
            if (profile != registered || force) {
                registered = profile
                PersonalLocation.configure(s)
            }
            evaluate(s)
        }
    }

    private fun cancel(app: Context) {
        endOverride()
        requested = null
        registered = null
        running = null
        app.stopService(Intent(app, TrackingService::class.java))
        PersonalLocation.remove(app)
    }

    private fun endOverride() {
        session = null
        until = 0
        forced = null
        expiry?.cancel()
        expiry = null
    }

    fun desired(s: TrackingState): List<String> {
        if (!s.authorized || !s.precise) return emptyList()
        val inside = s.ids("inside")
        val zone = s.zonesEnabled && s.ids("zoneTriggers").any { id ->
            Presence.inBand(id in inside, "$id#expanded" in inside, s.range)
        }
        val bt = (Build.VERSION.SDK_INT < 31 || s.app.checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED) &&
            s.ids("devices").intersect(s.ids("connected")).isNotEmpty()
        val auto = !Product.kiosk && s.regular && s.flag("background", true) && s.flag("automatic")
        val both = s.flag("both") && s.ids("devices").isNotEmpty() && s.ids("zoneTriggers").isNotEmpty()
        val current = session == s.registration
        if (current && forced != null) {
            val natural = Presence.reasons(auto, zone, bt, both, false)
            if (!s.remote || natural.isNotEmpty() == forced) {
                endOverride()
                return natural
            }
            if (forced == false) return emptyList()
        }
        return Presence.reasons(auto, zone, bt, both, current && SystemClock.elapsedRealtime() < until)
    }

    fun evaluate(s: TrackingState) {
        if (!s.current) return
        val reasons = desired(s)
        val configuration = reasons to s.interval
        if (reasons.isEmpty()) {
            if (requested != null || running != null) {
                requested = null
                running = null
                s.app.stopService(Intent(s.app, TrackingService::class.java))
                Delivery.trackingChanged()
            }
        } else if (requested != configuration) {
            requested = configuration
            try {
                ContextCompat.startForegroundService(s.app, Intent(s.app, TrackingService::class.java))
            } catch (_: RuntimeException) {
                failed(s)
            }
        }
    }

    fun started(s: TrackingState, reasons: List<String>) {
        running = s.registration to reasons
        Delivery.trackingChanged()
    }
    fun stopped() {
        running = null
        requested = null
        Delivery.trackingChanged()
    }
    fun failed(s: TrackingState) {
        endOverride()
        s.record("high_accuracy", "Android could not start precise tracking")
        stopped()
    }

    fun manual(s: TrackingState, enabled: Boolean) = setSession(s, enabled, null)

    private fun setSession(s: TrackingState, enabled: Boolean, force: Boolean?) {
        if (!s.current) return
        if (enabled && (!s.authorized || !s.precise)) return
        if (enabled && session == s.registration && SystemClock.elapsedRealtime() < until) return
        session = s.registration
        forced = force
        until = if (enabled) Presence.deadline(SystemClock.elapsedRealtime(), s.minutes) else 0
        expiry?.cancel()
        if (enabled) expiry = scope.launch {
            delay((until - SystemClock.elapsedRealtime()).coerceAtLeast(0L))
            until = 0
            forced = null
            SettingsStore(s.app).read()?.let { evaluate(TrackingState(s.app, it)) }
        }
        evaluate(s)
    }

    fun requestFromNotification(context: Context, home: Configuration, foreground: Boolean): Outcome {
        val s = TrackingState(context, home)
        if (!s.current || !s.remote) return Outcome.DENIED
        return LocationSharing.requestSingle(s, !foreground)
    }

    /** Companion controls high accuracy, never the local sharing or recovery grant. */
    fun companion(context: Context, home: Configuration, data: JSONObject, foreground: Boolean): Outcome {
        val s = TrackingState(context, home)
        if (!s.current || !s.remote) return Outcome.DENIED
        val command = data.opt("command")
        val start = command == "turn_on" || command == "force_on"
        if (start && (!s.precise || (!foreground && !LocationSharing.background(context)) ||
                !LocationManagerCompat.isLocationEnabled(context.getSystemService(LocationManager::class.java))))
            return Outcome.DENIED
        when (command) {
            "high_accuracy_set_update_interval" -> {
                val seconds = data.opt("high_accuracy_update_interval") as? Int ?: return Outcome.DENIED
                if (seconds !in 5..86400) return Outcome.DENIED
                s.prefs.edit { putInt("interval", seconds) }
                evaluate(s)
            }
            "turn_on", "force_on", "turn_off", "force_off" -> {
                // Only Personal can have selected automatic constraints. As in Companion,
                // force_off suspends the current trigger without disabling the next one.
                val configured = !Product.kiosk && s.regular && s.flag("background", true) &&
                    (s.zonesEnabled && s.ids("zoneTriggers").isNotEmpty() || s.ids("devices").isNotEmpty())
                val change = !Product.kiosk && command != "force_off" && (!start || configured) &&
                    s.flag("automatic") != start
                if (change) s.prefs.edit { putBoolean("automatic", start) }
                setSession(s, start, when (command) {
                    "force_off" -> false
                    "turn_off" -> null
                    else -> true
                })
                if (change) sync(context, home)
                if (start && requested == null) return Outcome.FAILED
            }
            else -> return Outcome.UNSUPPORTED
        }
        Delivery.trackingChanged()
        return Outcome.APPLIED
    }

    /** Only called after receipt confirmation on this registration's authenticated subscription. */
    fun command(context: Context, home: Configuration, event: JSONObject, foreground: Boolean) {
        val s = TrackingState(context, home)
        if (event.optString("kind") != "command" || !s.current || !s.remote) return
        val data = event.optJSONObject("data") ?: return
        val now = Instant.now().epochSecond
        if (data.optLong("issued_at") !in now - 30..now + 10 || data.length() != 3) return
        when (data.optString("command")) {
            "live_tracking" -> {
                val value = data.opt("value") as? Boolean ?: return
                if (!value || foreground || LocationSharing.background(context)) manual(s, value)
            }
            "tracking_duration" -> {
                val minutes = data.opt("value") as? Int ?: return
                if (Presence.duration(minutes)) s.prefs.edit { putInt("minutes", minutes) }
            }
            "request_location" -> if (data.isNull("value")) LocationSharing.requestSingle(s, !foreground)
        }
        Delivery.trackingChanged()
    }
}

class TrackingService : Service(), LocationListener {
    private val manager by lazy { getSystemService(LocationManager::class.java) }
    private var registration: String? = null
    override fun onBind(intent: Intent?) = null

    @SuppressLint("MissingPermission")
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val home = SettingsStore(this).read()
        if (home == null) { stopSelf(); return START_NOT_STICKY }
        val state = TrackingState(this, home)
        if (intent?.action == "stop_live" && registration == state.registration) Tracking.manual(state, false)
        val reasons = Tracking.desired(state)
        if (!state.current || reasons.isEmpty()) { stopSelf(); return START_NOT_STICKY }
        try {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel("tracking", "Location tracking", NotificationManager.IMPORTANCE_LOW))
            val note = Notification.Builder(this, "tracking")
                .setSmallIcon(android.R.drawable.ic_menu_mylocation)
                .setContentTitle("View • High accuracy location")
                .setContentText(reasons.joinToString(" · ")).setOngoing(true).setOnlyAlertOnce(true)
                .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
                    PendingIntent.FLAG_IMMUTABLE))
            if ("Live Tracking" in reasons) note.addAction(Notification.Action.Builder(null, "Stop live tracking",
                PendingIntent.getService(this, 11, Intent(this, TrackingService::class.java).setAction("stop_live"),
                    PendingIntent.FLAG_IMMUTABLE)).build())
            startForeground(41726, note.build())
            manager.removeUpdates(this)
            val provider = when {
                Build.VERSION.SDK_INT >= 31 && manager.isProviderEnabled(LocationManager.FUSED_PROVIDER) ->
                    LocationManager.FUSED_PROVIDER
                manager.isProviderEnabled(LocationManager.GPS_PROVIDER) -> LocationManager.GPS_PROVIDER
                else -> error("No provider")
            }
            registration = state.registration
            if (Build.VERSION.SDK_INT >= 31) {
                val request = android.location.LocationRequest.Builder(state.interval * 1000L)
                    .setQuality(android.location.LocationRequest.QUALITY_HIGH_ACCURACY).build()
                manager.requestLocationUpdates(provider, request, mainExecutor, this)
            } else manager.requestLocationUpdates(provider, state.interval * 1000L, 0f, this, Looper.getMainLooper())
            Tracking.started(state, reasons)
        } catch (_: RuntimeException) {
            Tracking.failed(state)
            stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onLocationChanged(location: Location) {
        val home = SettingsStore(this).read() ?: return stopSelf()
        val s = TrackingState(this, home)
        if (s.registration != registration || !s.current || Tracking.desired(s).isEmpty()) return stopSelf()
        Tracking.evaluate(s)
        Tracking.scope.launch(Dispatchers.IO) {
            LocationSharing.send(s, location, "high_accuracy", false)
        }
    }

    override fun onProviderDisabled(provider: String) { stopSelf() }
    override fun onProviderEnabled(provider: String) = Unit
    @Deprecated("Legacy Android")
    override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
    override fun onDestroy() {
        manager.removeUpdates(this)
        Tracking.stopped()
        super.onDestroy()
    }
}

class LocationRestart : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val home = SettingsStore(context).read() ?: return
        SensorScheduler.sync(context, home)
        LocationSharing.schedule(context, home)
    }
}
