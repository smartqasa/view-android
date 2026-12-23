package com.smartqasa.view.sensors

import android.annotation.SuppressLint
import android.content.Context
import android.location.Address
import android.location.Geocoder
import android.location.Location
import android.location.LocationManager
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import android.os.CancellationSignal
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.net.URI
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

/** Only the current foreground session. Never persist addresses, notification data or location fixes. */
internal class SensorWindow {
    private data class Lookup(val checked: Long, val network: Network, val value: String?)
    private val recent = mutableMapOf<String, Lookup>()
    private var selected = emptySet<String>()
    @Volatile var epoch = 0L
        private set
    @Volatile var wantsRemoval = false
        private set
    @Volatile var lastRemoved: String? = null
        private set

    @Synchronized fun clear() {
        epoch++
        recent.clear()
        selected = emptySet()
        wantsRemoval = false
        lastRemoved = null
    }

    @Synchronized fun retain(keys: Set<String>) {
        if (!keys.containsAll(selected)) epoch++
        selected = keys.toSet()
        recent.keys.retainAll(keys)
        wantsRemoval = "phone_last_removed_notification" in keys
        if (!wantsRemoval) lastRemoved = null
    }

    /** A queued permission check cannot reopen a selection that the user has since cleared. */
    @Synchronized fun beginSample(start: Long, keys: Set<String>): Long? {
        if (epoch != start) return null
        retain(keys)
        return epoch
    }

    @Synchronized fun removed(source: String) {
        if (wantsRemoval) lastRemoved = source
    }

    suspend fun lookup(context: Context, key: String, start: Long): String? {
        if (key == "phone_geocoded_location" &&
            !LocationManagerCompat.isLocationEnabled(context.getSystemService(LocationManager::class.java))) {
            synchronized(this) { recent.remove(key) }
            return null
        }
        val manager = context.getSystemService(ConnectivityManager::class.java)
        val network = manager.activeNetwork ?: return null
        val now = SystemClock.elapsedRealtime()
        synchronized(this) {
            if (epoch != start || key !in selected) return null
            val prior = recent[key]
            if (prior != null && prior.network == network && now - prior.checked < 300_000) return prior.value
        }
        val result = when (key) {
            "phone_public_ip" -> publicIp()
            "phone_geocoded_location" -> streetAddress(context, start)
            else -> return null
        }
        synchronized(this) {
            if (epoch != start || key !in selected || manager.activeNetwork != network || !DeviceSensors.granted(context, key))
                return null
            recent[key] = Lookup(now, network, result)
        }
        return result
    }

    /** A fixed endpoint with no session, redirects, device identifiers or Home Assistant credentials. */
    private suspend fun publicIp(): String? = suspendCancellableCoroutine { continuation ->
        val call = client.newCall(Request.Builder().url("https://api64.ipify.org/").build())
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = continuation.resume(null)
            override fun onResponse(call: Call, response: Response) {
                val value = response.use {
                    runCatching {
                        if (it.isSuccessful) ip(it.peekBody(66).string()) else null
                    }.getOrNull()
                }
                continuation.resume(value)
            }
        })
    }

    @SuppressLint("MissingPermission") // Precise location is checked on entry and checked again before geocoding.
    @Suppress("DEPRECATION")
    private suspend fun streetAddress(context: Context, start: Long): String? {
        if (!Geocoder.isPresent()) return null
        val manager = context.getSystemService(LocationManager::class.java)
        if (!LocationManagerCompat.isLocationEnabled(manager)) return null
        val provider = when {
            Build.VERSION.SDK_INT >= 31 && manager.isProviderEnabled(LocationManager.FUSED_PROVIDER) ->
                LocationManager.FUSED_PROVIDER
            manager.isProviderEnabled(LocationManager.NETWORK_PROVIDER) -> LocationManager.NETWORK_PROVIDER
            manager.isProviderEnabled(LocationManager.GPS_PROVIDER) -> LocationManager.GPS_PROVIDER
            else -> return null
        }
        val fix = suspendCancellableCoroutine<Location?> { waiting ->
            val signal = CancellationSignal()
            waiting.invokeOnCancellation { signal.cancel() }
            LocationManagerCompat.getCurrentLocation(manager, provider, signal,
                ContextCompat.getMainExecutor(context)) { waiting.resume(it) }
        } ?: return null
        val home = com.smartqasa.view.SettingsStore(context).read() ?: return null
        val tracking = com.smartqasa.view.mobile.TrackingState(context, home)
        if (!tracking.exact || !fix.hasAccuracy() || fix.accuracy > tracking.number("geocodeAccuracy", 200) ||
            SystemClock.elapsedRealtimeNanos() - fix.elapsedRealtimeNanos !in 0L..120_000_000_000L ||
            !DeviceSensors.granted(context, "phone_geocoded_location") || DeviceSensors.visible !== this ||
            epoch != start) return null
        val geocoder = Geocoder(context)
        return if (Build.VERSION.SDK_INT >= 33) suspendCancellableCoroutine { waiting ->
            geocoder.getFromLocation(fix.latitude, fix.longitude, 1, object : Geocoder.GeocodeListener {
                override fun onGeocode(addresses: MutableList<Address>) =
                    waiting.resume(addresses.firstOrNull()?.getAddressLine(0))
                override fun onError(errorMessage: String?) = waiting.resume(null)
            })
        } else runInterruptible {
            geocoder.getFromLocation(fix.latitude, fix.longitude, 1)?.firstOrNull()?.getAddressLine(0)
        }
    }

    companion object {
        private val client by lazy {
            OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
                .retryOnConnectionFailure(false).callTimeout(2, TimeUnit.SECONDS).build()
        }

        internal fun ip(raw: String): String? {
            val value = raw.trim()
            if (raw.length > 64 || value.isEmpty() || value.any { it !in "0123456789abcdefABCDEF:." }) return null
            // URI accepts bracketed IPv6 literals without attempting DNS for malformed input.
            val valid = if (':' in value) runCatching { URI("https://[$value]/").host != null }.getOrDefault(false)
                else value.split('.').let { parts ->
                    parts.size == 4 && parts.all { part ->
                        part.toIntOrNull()?.let { it in 0..255 && it.toString() == part } == true
                    }
                }
            return value.takeIf { valid }
        }
    }
}
