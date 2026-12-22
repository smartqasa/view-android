package com.smartqasa.view.updates

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.os.Build
import com.smartqasa.view.BuildConfig
import com.smartqasa.view.Configuration
import com.smartqasa.view.SettingsStore
import com.smartqasa.view.mobile.ManagedDevice
import com.smartqasa.view.mobile.Outcome
import java.io.File
import java.io.IOException
import java.time.ZonedDateTime
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal enum class Trigger { CHECK, INSTALL, PERIODIC }

internal fun planned(config: Configuration, log: UpdateLog, time: ZonedDateTime): Trigger? {
    if (!config.display.kiosk || !(config.overnight || config.remoteUpdates)) return null
    val now = time.toInstant().toEpochMilli()
    if (now - log.lastAttempt in 0L until 1_800_000L) return null
    if (config.overnight && time.hour in 2..4 && log.lastNight != time.toLocalDate().toString())
        return Trigger.INSTALL
    if (now - log.checked(config.beta) !in 0L until 21_600_000L) return Trigger.CHECK
    return null
}

internal object Updates {
    private const val JOB = 41723
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val busy = AtomicBoolean()
    fun supported(context: Context, config: Configuration) =
        Build.VERSION.SDK_INT >= 31 && config.display.kiosk && ManagedDevice(context).isOwner()

    fun schedule(context: Context, config: Configuration) {
        val scheduler = context.getSystemService(JobScheduler::class.java)
        val enabled = config.overnight && supported(context, config)
        if (!enabled) {
            if (scheduler.getPendingJob(JOB) != null) scheduler.cancel(JOB)
        } else if (scheduler.getPendingJob(JOB) == null) {
            val job = JobInfo.Builder(JOB, ComponentName(context, OvernightJob::class.java))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setPersisted(true)
                .setPeriodic(60 * 60 * 1000L).build()
            if (runCatching { scheduler.schedule(job) }.getOrNull() != JobScheduler.RESULT_SUCCESS)
                UpdateLog(context, config.beta).status("Overnight checks need View open")
        }
    }

    fun request(context: Context, config: Configuration, trigger: Trigger, remote: Boolean = false,
        worker: CoroutineScope = scope, source: ReleaseSource = GitHub): Outcome {
        val app = context.applicationContext
        if (!supported(app, config)) return Outcome.UNSUPPORTED
        if (remote && !config.remoteUpdates) return Outcome.DENIED
        if (!busy.compareAndSet(false, true)) return Outcome.BUSY
        // Reserve synchronously. Completion also releases a job cancelled before dispatch.
        var dispatched = false
        try {
            val log = UpdateLog(app, config.beta)
            log.reconcile(System.currentTimeMillis())
            if (log.pending >= 0) return Outcome.BUSY
            if (trigger != Trigger.PERIODIC) log.status(if (trigger == Trigger.CHECK) "Checking" else "Preparing update")
            worker.launch { perform(app, config, trigger, remote, source) }.invokeOnCompletion {
                try {
                    if (it is CancellationException && log.pending < 0) log.status("Update cancelled")
                } finally {
                    busy.set(false)
                }
            }
            dispatched = true
            return Outcome.REQUESTED
        } finally {
            if (!dispatched) busy.set(false)
        }
    }

    suspend fun run(app: Context, saved: Configuration, trigger: Trigger, remote: Boolean = false,
        source: ReleaseSource = GitHub) {
        if (Build.VERSION.SDK_INT < 31 || !supported(app, saved) || !busy.compareAndSet(false, true)) return
        try {
            perform(app, saved, trigger, remote, source)
        } finally {
            busy.set(false)
        }
    }

    private suspend fun perform(app: Context, saved: Configuration, trigger: Trigger, remote: Boolean,
        source: ReleaseSource) {
        if (Build.VERSION.SDK_INT < 31) return
        val log = UpdateLog(app, saved.beta)
        val work = currentCoroutineContext()
        val temp = File(app.cacheDir, "view-upgrade.apk")
        try {
            val now = ZonedDateTime.now()
            val millis = now.toInstant().toEpochMilli()
            log.reconcile(millis)
            if (log.pending >= 0) return
            val action = if (trigger == Trigger.PERIODIC) planned(saved, log, now) ?: return else trigger
            val automatic = trigger == Trigger.PERIODIC && action == Trigger.INSTALL
            fun authorized(): Boolean {
                work.ensureActive()
                val live = SettingsStore(app).read() ?: return false
                return supported(app, live) && saved.beta == live.beta && saved.installId == live.installId &&
                    saved.dashboard.origin == live.dashboard.origin &&
                    (!remote || live.remoteUpdates && saved.sameDelivery(live)) &&
                    (!automatic || live.overnight && ZonedDateTime.now().hour in 2..4) &&
                    (trigger != Trigger.PERIODIC || live.remoteUpdates || live.overnight)
            }
            if (!authorized()) {
                if (trigger != Trigger.PERIODIC) log.status("Update superseded by a settings change")
                return
            }
            log.attempt(millis, null)
            log.status("Checking")
            val release = source.latest(saved.beta)
            check(authorized())
            log.found(release, saved.beta, millis)
            val night = if (automatic) now.toLocalDate().toString() else null
            if (release == null || release.code <= BuildConfig.VERSION_CODE || action == Trigger.CHECK) {
                log.attempt(millis, night)
                log.status(when {
                    release == null -> "No release on this channel"
                    release.code < BuildConfig.VERSION_CODE -> "Installed version is newer"
                    release.code == BuildConfig.VERSION_CODE -> "Up to date"
                    else -> "Update available"
                })
                return
            }
            log.status("Downloading")
            source.download(release, temp) { percent ->
                check(authorized())
                log.status("Downloading $percent%")
            }
            log.status("Verifying")
            log.attempt(millis, night)
            Installer(app, log).install(release, temp, ::authorized)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: IOException) {
            log.status("Download failed. Check the network and storage.")
        } catch (_: SecurityException) {
            log.status("Blocked by Android")
        } catch (_: IllegalStateException) {
            log.status("Update stopped. Check settings and retry.")
        } catch (_: Exception) {
            log.status("Update could not be verified")
        } finally {
            temp.delete()
        }
    }
}

class OvernightJob : JobService() {
    private var work: Job? = null
    override fun onStartJob(params: JobParameters): Boolean {
        val saved = SettingsStore(this).read() ?: return false
        if (!saved.overnight || !Updates.supported(this, saved)) return false
        work = CoroutineScope(Dispatchers.IO).launch {
            Updates.run(applicationContext, saved, Trigger.PERIODIC)
            withContext(Dispatchers.Main) { jobFinished(params, false) }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        work?.cancel()
        return false
    }
}
