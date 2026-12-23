package com.smartqasa.view.mobile

import android.Manifest
import android.annotation.SuppressLint
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.Geocoder
import com.smartqasa.view.Product
import androidx.core.content.edit
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import android.location.LocationManager
import android.os.Build
import android.os.CancellationSignal
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import com.smartqasa.view.Configuration
import com.smartqasa.view.SettingsStore
import com.smartqasa.view.connection.Session
import com.smartqasa.view.connection.HomeRoutes
import com.smartqasa.view.connection.withDevice
import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.core.HomeNetwork
import com.smartqasa.view.discovery.canReachLocalHomes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Instant
import org.json.JSONObject
import kotlin.coroutines.resume

/** Only an explicit choice for this registration can start sampling. No offline queue of coordinates. */
internal object LocationSharing {
    const val INTERVAL = 15 * 60_000L
    private const val JOB = 41724

    fun permitted(app: Context) =
        app.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            app.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    fun background(app: Context) = permitted(app) && (Build.VERSION.SDK_INT < 29 ||
        app.checkSelfPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED)

    fun enabled(saved: Configuration) =
        saved.shareLocation && !saved.installId.isNullOrBlank() && !saved.credential.isNullOrBlank() &&
            (!saved.httpOnly || HomeNetwork.trusted(saved.network))

    fun accurateRetry(s: TrackingState) {
        if (!s.current || !s.regular || !s.flag("single", true) || !background(s.app)) return
        val work = JobInfo.Builder(JOB + 1, ComponentName(s.app, LocationJob::class.java))
            .setExtras(android.os.PersistableBundle().apply { putString("registration", s.registration) })
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setOverrideDeadline(0L).build()
        s.app.getSystemService(JobScheduler::class.java).schedule(work)
    }

    fun schedule(app: Context, saved: Configuration) {
        Tracking.sync(app, saved)
        val scheduler = app.getSystemService(JobScheduler::class.java)
        if (!enabled(saved) || !background(app)) {
            if (scheduler.getPendingJob(JOB) != null) scheduler.cancel(JOB)
        } else if (scheduler.getPendingJob(JOB) == null) {
            val job = JobInfo.Builder(JOB, ComponentName(app, LocationJob::class.java))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setPersisted(true).setPeriodic(INTERVAL).build()
            runCatching { scheduler.schedule(job) }
        }
    }

    /** Even a dashboard allowed on any network cannot send coordinates to an unrecognized HTTP host. */
    fun destination(saved: Configuration, current: String?): Dashboard? {
        if (!enabled(saved)) return null
        return saved.controlRoute(current) ?: saved.route(current)?.takeIf {
            HomeNetwork.trusted(saved.network) && current == saved.network
        }
    }

    internal fun payload(fix: Location): JSONObject? {
        val age = SystemClock.elapsedRealtimeNanos() - fix.elapsedRealtimeNanos
        if (age !in 0..120_000_000_000L || !fix.hasAccuracy() || !fix.accuracy.isFinite() || fix.accuracy < 0 ||
            fix.latitude !in -90.0..90.0 || fix.longitude !in -180.0..180.0) return null
        val timestamp = if (fix.time > 0) Instant.ofEpochMilli(fix.time) else Instant.now()
        return JSONObject().put("latitude", fix.latitude).put("longitude", fix.longitude)
            .put("accuracy", fix.accuracy.toDouble()).put("timestamp", timestamp.toString())
    }

    @SuppressLint("MissingPermission") // Rechecked immediately before the request and each transmission.
    private suspend fun currentFix(app: Context, precise: Boolean = false): Location? {
        val manager = app.getSystemService(LocationManager::class.java)
        if (!permitted(app) || !LocationManagerCompat.isLocationEnabled(manager)) return null
        val provider = when {
            Build.VERSION.SDK_INT >= 31 && manager.isProviderEnabled(LocationManager.FUSED_PROVIDER) ->
                LocationManager.FUSED_PROVIDER
            manager.isProviderEnabled(LocationManager.NETWORK_PROVIDER) -> LocationManager.NETWORK_PROVIDER
            else -> null
        }
        suspend fun sample(source: String, timeout: Long): Location? = withTimeoutOrNull(timeout) {
            suspendCancellableCoroutine { continuation ->
                val cancellation = CancellationSignal()
                continuation.invokeOnCancellation { cancellation.cancel() }
                LocationManagerCompat.getCurrentLocation(manager, source, cancellation,
                    ContextCompat.getMainExecutor(app)) { continuation.resume(it) }
            }
        }
        if (precise && manager.isProviderEnabled(LocationManager.GPS_PROVIDER) &&
            app.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
            sample(LocationManager.GPS_PROVIDER, 9_000)?.let { return it }
        }
        // Some devices advertise a fused provider without a working network location service.
        val balanced = provider?.let { sample(it, 12_000) }
        if (balanced != null && payload(balanced) != null) return balanced
        if (!manager.isProviderEnabled(LocationManager.GPS_PROVIDER) ||
            app.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) return null
        return sample(LocationManager.GPS_PROVIDER, 18_000)
    }

    private val delivery = Mutex()
    private data class Last(val registration: String, val identity: String, val timestamp: Long, val at: Long)
    private var last: Last? = null

    suspend fun report(routes: HomeRoutes, saved: Configuration, inBackground: Boolean) {
        val s = TrackingState(routes.app, saved)
        if (!s.current || !s.regular || !s.flag("background", true)) return
        if (inBackground && !background(s.app)) return
        if (!Product.kiosk && s.flag("fused") && inBackground) return
        try {
            val fix = currentFix(s.app)
            if (fix == null) s.record("background", "No fix")
            else send(s, fix, "background", inBackground)
        } catch (ex: SecurityException) { s.record("background", "Permission denied") }
    }

    /** Reserve before acknowledging a request so a blocked or rate-limited fix isn't reported as accepted. */
    @Synchronized
    private fun reserveSingle(s: TrackingState, inBackground: Boolean, requested: Boolean): Outcome {
        if (!s.current || !s.flag("single", true) || !s.authorized ||
            (inBackground && !background(s.app)) || (!s.regular && !requested) ||
            !LocationManagerCompat.isLocationEnabled(s.app.getSystemService(LocationManager::class.java)))
            return Outcome.DENIED
        val now = System.currentTimeMillis()
        if (now - s.prefs.getLong("singleAt", 0) < s.number("minimumTime", 60) * 1000L) {
            s.record("single", "Minimum time")
            return Outcome.BUSY
        }
        s.prefs.edit { putLong("singleAt", now) }
        return Outcome.APPLIED
    }

    fun requestSingle(s: TrackingState, inBackground: Boolean): Outcome {
        if (!s.remote) return Outcome.DENIED
        val outcome = reserveSingle(s, inBackground, requested = true)
        if (outcome == Outcome.APPLIED) Tracking.scope.launch(Dispatchers.IO) {
            sampleSingle(s, inBackground, remote = true)
        }
        return outcome
    }

    suspend fun single(s: TrackingState, inBackground: Boolean, requested: Boolean = false) {
        if (reserveSingle(s, inBackground, requested) == Outcome.APPLIED)
            sampleSingle(s, inBackground, remote = false)
    }

    private suspend fun sampleSingle(s: TrackingState, inBackground: Boolean, remote: Boolean) {
        try {
            for (attempt in 1..5) {
                if (!s.current || !s.authorized || !s.flag("single", true) || remote && !s.remote ||
                    inBackground && !background(s.app)) return
                val fix = currentFix(s.app, true)
                if (fix != null && payload(fix) != null &&
                    fix.accuracy <= s.limit("single") * (if (attempt == 5) 2 else 1)) {
                    send(s, fix, "single", inBackground, retry = attempt == 5, remoteRequest = remote)
                    return
                }
                if (attempt < 5) kotlinx.coroutines.delay(5000)
            }
            s.record("single", "No accurate fix")
        } catch (ex: SecurityException) { s.record("single", "Permission denied") }
    }

    @Suppress("DEPRECATION")
    private fun address(s: TrackingState, fix: Location): String? {
        if (!s.exact || !s.precise || !s.home.reports || "phone_geocoded_location" !in s.home.phoneSensors ||
            !s.flag("syncAddress") || fix.accuracy > s.number("geocodeAccuracy", 200)) return null
        return runCatching {
            Geocoder(s.app).getFromLocation(fix.latitude, fix.longitude, 1)?.firstOrNull()
                ?.getAddressLine(0)?.replace('\n', ' ')?.take(80)?.takeIf { it.isNotBlank() }
        }.getOrNull()
    }

    suspend fun send(s: TrackingState, fix: Location, source: String, inBackground: Boolean,
        zone: String? = null, retry: Boolean = false, remoteRequest: Boolean = false) = delivery.withLock {
        val app = s.app
        val store = SettingsStore(app)
        val routes = HomeRoutes(app, backgroundLocation = inBackground)
        val work = currentCoroutineContext()
        val sharing = s.zoneOnly
        fun reject(reason: String) = s.record(source, reason, fix.accuracy, zone)
        fun target(): Dashboard? {
            work.ensureActive()
            val home = store.read() ?: return null
            if (!s.current || !s.home.sameDelivery(home) || s.home.shareLocation != home.shareLocation ||
                home.phoneSensors != s.home.phoneSensors || home.reports != s.home.reports ||
                !s.authorized || s.zoneOnly != sharing || inBackground && !background(app)) return null
            if (!s.regular && (!s.recovery || source !in setOf("single", "high_accuracy"))) return null
            if (remoteRequest && (!s.remote || !s.flag("single", true))) return null
            if (source == "high_accuracy" && Tracking.active(s).isEmpty()) return null
            val authorized = if (s.regular) home else home.copy(shareLocation = true)
            return destination(authorized, routes.currentFor(home.network))?.takeIf { !it.local || app.canReachLocalHomes() }
        }
        try {
            val site = target() ?: return@withLock reject("No permitted route")
            val fields = payload(fix) ?: return@withLock reject("Invalid or stale fix")
            val now = SystemClock.elapsedRealtime()
            val prior = last?.takeIf { it.registration == s.registration }
            val limit = s.limit(source) * if (retry) 2 else 1
            val identity = "${fix.latitude}/${fix.longitude}/$sharing"
            val reason = Presence.rejected(now - fix.elapsedRealtimeNanos / 1_000_000, fix.accuracy, limit,
                prior != null && fix.time <= prior.timestamp, prior?.identity == identity,
                prior?.let { now - it.at } ?: Long.MAX_VALUE, source != "background")
            if (reason != null) return@withLock reject(reason)
            fields.put("source", source)
            if (sharing) {
                val membership = s.zoneIds(fix) ?: return@withLock reject("Awaiting zones")
                fields.remove("latitude")
                fields.remove("longitude")
                fields.put("zones", JSONArray(membership))
            } else if (!site.usesHttp) {
                address(s, fix)?.let { fields.put("address", it) }
            }
            val network = routes.activeNetwork ?: return@withLock reject("Offline")
            val sent = withContext(Dispatchers.Main.immediate) {
                Delivery.fix(s.home, site.origin, fields) {
                    network == routes.activeNetwork && target()?.origin == site.origin
                }
            }
            if (!sent) Session.guarded(s.home, site) {
                check(network == routes.activeNetwork && target()?.origin == site.origin)
            }.withDevice(app) { protocol ->
                check(target()?.origin == site.origin)
                protocol.reportLocation(fields, s.home.reports)
            }
            last = Last(s.registration, identity, fix.time, now)
            s.record(source, "Sent", fix.accuracy, zone)
        } catch (cancelled: CancellationException) {
            reject("Cancelled")
            throw cancelled
        } catch (_: Exception) {
            reject("Delivery failed")
        }
    }
}

/** Periodic, best-effort updates, independent of alerts or the dashboard lifecycle. */
class LocationJob : JobService() {
    private val tasks = mutableMapOf<Int, Job>()
    override fun onStartJob(params: JobParameters): Boolean {
        val saved = SettingsStore(this).read() ?: return false
        if (!LocationSharing.enabled(saved) || !LocationSharing.background(this)) return false
        val routes = HomeRoutes(this, backgroundLocation = true)
        tasks[params.jobId] = CoroutineScope(Dispatchers.IO).launch {
            val s = TrackingState(applicationContext, saved)
            val registration = params.extras.getString("registration")
            try {
                if (registration != null) {
                    if (registration == s.registration) LocationSharing.single(s, true)
                } else {
                    if (s.flag("history")) s.history()
                    if (!Product.kiosk && (!s.flag("fused") || s.prefs.contains("error")))
                        Tracking.sync(applicationContext, saved, true)
                    LocationSharing.report(routes, saved, inBackground = true)
                }
            } finally {
                withContext(Dispatchers.Main) {
                    tasks.remove(params.jobId)
                    jobFinished(params, false)
                }
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        tasks.remove(params.jobId)?.cancel()
        return false
    }
}
