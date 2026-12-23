package com.smartqasa.view

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.edit
import com.google.android.gms.location.*
import com.smartqasa.view.mobile.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.coroutines.resume

@SuppressLint("MissingPermission")
internal object PersonalLocation {
    private const val FUSED = "com.smartqasa.view.FUSED"
    private const val FENCE = "com.smartqasa.view.FENCE"
    private val registration = Mutex()
    private fun intent(app: Context, action: String, id: String = ""): PendingIntent {
        val change = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
        return PendingIntent.getBroadcast(app, 0, Intent(app, LocationEvents::class.java)
            .setAction(action).putExtra("registration", id), PendingIntent.FLAG_UPDATE_CURRENT or change)
    }

    private suspend fun com.google.android.gms.tasks.Task<*>.done() =
        suspendCancellableCoroutine { next -> addOnCompleteListener { next.resume(it.isSuccessful) } }

    private suspend fun unregister(app: Context) {
        LocationServices.getFusedLocationProviderClient(app).removeLocationUpdates(intent(app, FUSED)).done()
        LocationServices.getGeofencingClient(app).removeGeofences(intent(app, FENCE)).done()
    }

    fun remove(context: Context) {
        Tracking.scope.launch { registration.withLock { runCatching { unregister(context) } } }
    }

    fun configure(state: TrackingState) {
        val app = state.app
        Tracking.scope.launch {
            registration.withLock {
                if (!state.current) return@withLock
                state.prefs.edit { putInt("fences", 0); remove("error"); putBoolean("fused", false) }
                try {
                    unregister(app)
                    if (!state.current || !state.regular || !LocationSharing.background(app)) return@withLock
                    if (state.flag("background", true)) {
                        val request = LocationRequest.Builder(Priority.PRIORITY_BALANCED_POWER_ACCURACY, 60_000)
                            .setMinUpdateIntervalMillis(30_000).setMaxUpdateDelayMillis(200_000).build()
                        val ok = LocationServices.getFusedLocationProviderClient(app)
                            .requestLocationUpdates(request, intent(app, FUSED, state.registration)).done()
                        if (!state.current) return@withLock
                        state.prefs.edit {
                            putBoolean("fused", ok)
                            if (!ok) putString("error", "Background location registration failed")
                        }
                    }
                    if (!state.zonesEnabled || !state.precise) return@withLock
                    val fences = mutableListOf<Geofence>()
                    var overflow = false
                    for (zone in state.places) {
                        fun add(suffix: String, range: Int) {
                            if (fences.size == 100) { overflow = true; return }
                            fences += Geofence.Builder().setRequestId(zone.id + suffix)
                                .setCircularRegion(zone.lat, zone.lon, zone.radius.toFloat() + range)
                                .setExpirationDuration(Geofence.NEVER_EXPIRE)
                                .setTransitionTypes(Geofence.GEOFENCE_TRANSITION_ENTER or Geofence.GEOFENCE_TRANSITION_EXIT)
                                .build()
                        }
                        add("", 0)
                        if (state.flag("automatic") && zone.id in state.ids("zoneTriggers") && state.range > 0)
                            add("#expanded", state.range)
                    }
                    if (fences.isEmpty()) return@withLock
                    val request = GeofencingRequest.Builder().addGeofences(fences)
                        .setInitialTrigger(GeofencingRequest.INITIAL_TRIGGER_ENTER or GeofencingRequest.INITIAL_TRIGGER_EXIT).build()
                    val ok = LocationServices.getGeofencingClient(app)
                        .addGeofences(request, intent(app, FENCE, state.registration)).done()
                    if (state.current) state.prefs.edit {
                        putInt("fences", if (ok) fences.size else 0)
                        if (!ok) putString("error", "Android rejected geofences")
                        else if (overflow) putString("error", "Android limit of 100 geofences reached")
                    }
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    if (state.current) state.prefs.edit { putString("error", "Location service unavailable") }
                }
            }
        }
        refreshBluetooth(state)
    }

    private fun canConnect(context: Context) = Build.VERSION.SDK_INT < 31 ||
        context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    fun paired(context: Context): Map<String, String> = runCatching {
        if (!canConnect(context)) return emptyMap()
        context.getSystemService(BluetoothManager::class.java)?.adapter?.bondedDevices.orEmpty()
            .associate { it.address to (it.name ?: it.address) }
    }.getOrDefault(emptyMap())

    private fun refreshBluetooth(state: TrackingState) {
        val app = state.app
        val adapter = app.getSystemService(BluetoothManager::class.java)?.adapter
        state.prefs.edit { remove("connected") }
        if (!state.flag("automatic") || !canConnect(app) || adapter == null ||
            state.ids("devices").isEmpty()) return
        for (type in listOf(BluetoothProfile.A2DP, BluetoothProfile.HEADSET, BluetoothProfile.GATT)) {
            runCatching {
                adapter.getProfileProxy(app, object : BluetoothProfile.ServiceListener {
                    override fun onServiceDisconnected(profile: Int) = Unit
                    override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
                        try {
                            if (!state.current || !canConnect(app)) return
                            val ids = proxy.connectedDevices.map { it.address }.intersect(state.ids("devices"))
                            state.prefs.edit { putStringSet("connected", state.ids("connected") + ids) }
                            Tracking.evaluate(state)
                        } catch (_: SecurityException) {
                            // Nearby-device access was withdrawn.
                        } finally { adapter.closeProfileProxy(profile, proxy) }
                    }
                }, type)
            }
        }
    }

    fun handle(state: TrackingState, event: Intent): (suspend () -> Unit)? {
        if (!state.current || !state.regular) return null
        val action = event.action
        if (action == BluetoothDevice.ACTION_ACL_CONNECTED || action == BluetoothDevice.ACTION_ACL_DISCONNECTED ||
            action == android.bluetooth.BluetoothAdapter.ACTION_STATE_CHANGED) {
            if (!canConnect(state.app) || !state.flag("automatic")) return null
            if (action == android.bluetooth.BluetoothAdapter.ACTION_STATE_CHANGED) refreshBluetooth(state)
            else {
                @Suppress("DEPRECATION")
                val device = event.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE) ?: return null
                val id = device.address
                if (id !in state.ids("devices")) return null
                val connected = state.ids("connected")
                state.prefs.edit { putStringSet("connected",
                    if (action == BluetoothDevice.ACTION_ACL_CONNECTED) connected + id else connected - id) }
            }
            Tracking.evaluate(state)
            return null
        }
        if (event.getStringExtra("registration") != state.registration || !LocationSharing.background(state.app))
            return null
        if (action == FUSED && state.flag("background", true)) {
            val fix = LocationResult.extractResult(event)?.lastLocation ?: return null
            return { LocationSharing.send(state, fix, "background", true) }
        }
        if (action != FENCE || !state.zonesEnabled) return null
        val change = GeofencingEvent.fromIntent(event) ?: return null
        if (change.hasError()) {
            state.prefs.edit { putString("error", "Geofence error ${change.errorCode}"); putInt("fences", 0) }
            return null
        }
        val entered = change.geofenceTransition == Geofence.GEOFENCE_TRANSITION_ENTER
        if (!entered && change.geofenceTransition != Geofence.GEOFENCE_TRANSITION_EXIT) return null
        val ids = change.triggeringGeofences.orEmpty().map { it.requestId }
        val old = state.ids("inside")
        state.prefs.edit { putStringSet("inside", if (entered) old + ids else old - ids.toSet()) }
        Tracking.evaluate(state)
        val fix = change.triggeringLocation
        return {
            val source = if (entered) "zone_entry" else "zone_exit"
            if (fix == null || fix.accuracy > state.limit(source)) {
                state.record(source, "Insufficient accuracy", fix?.accuracy, ids.joinToString())
                LocationSharing.accurateRetry(state)
            } else LocationSharing.send(state, fix, source, true, ids.joinToString())
        }
    }
}

class LocationEvents : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val home = SettingsStore(context).read() ?: return
        val work = PersonalLocation.handle(TrackingState(context, home), intent) ?: return
        val pending = goAsync()
        Tracking.scope.launch(Dispatchers.IO) {
            try { withTimeoutOrNull(8500) { work() } } finally { pending.finish() }
        }
    }
}
