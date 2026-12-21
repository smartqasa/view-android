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

/** Only an explicit choice for this registration can start sampling. No stored history or offline queue. */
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

    fun schedule(app: Context, saved: Configuration) {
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
    private suspend fun currentFix(app: Context): Location? {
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
        // Some devices advertise a fused provider without a working network location service.
        val balanced = provider?.let { sample(it, 12_000) }
        if (balanced != null && payload(balanced) != null) return balanced
        if (!manager.isProviderEnabled(LocationManager.GPS_PROVIDER) ||
            app.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) return null
        return sample(LocationManager.GPS_PROVIDER, 18_000)
    }

    suspend fun report(routes: HomeRoutes, saved: Configuration, inBackground: Boolean) {
        val app = routes.app
        val store = SettingsStore(app)
        val work = currentCoroutineContext()
        fun target(): Dashboard? {
            work.ensureActive()
            if (!permitted(app) || inBackground && !background(app)) return null
            val live = store.read() ?: return null
            if (live.installId != saved.installId || live.credential != saved.credential ||
                live.dashboard.origin != saved.dashboard.origin || !enabled(live)) return null
            return destination(live, routes.currentFor(live.network))?.takeIf { !it.local || app.canReachLocalHomes() }
        }
        try {
            val site = target() ?: return
            val data = payload(currentFix(app) ?: return) ?: return
            val network = routes.activeNetwork ?: return
            Session.guarded(saved, site) {
                check(network == routes.activeNetwork && target()?.origin == site.origin)
            }.withDevice(app) { protocol ->
                val live = store.read() ?: return@withDevice
                if (saved.sameDelivery(live) && enabled(live))
                    protocol.reportLocation(data, live.reports)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // A lost permission, changed route or failed request discards this sample.
        }
    }
}

/** Periodic, best-effort updates, independent of alerts or the dashboard lifecycle. */
class LocationJob : JobService() {
    private var work: Job? = null
    override fun onStartJob(params: JobParameters): Boolean {
        val saved = SettingsStore(this).read() ?: return false
        if (!LocationSharing.enabled(saved) || !LocationSharing.background(this)) return false
        val routes = HomeRoutes(this, backgroundLocation = true)
        work = CoroutineScope(Dispatchers.IO).launch {
            LocationSharing.report(routes, saved, inBackground = true)
            withContext(Dispatchers.Main) { jobFinished(params, false) }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        work?.cancel()
        return false
    }
}
