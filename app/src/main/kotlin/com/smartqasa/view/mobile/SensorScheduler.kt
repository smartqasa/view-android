package com.smartqasa.view.mobile

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.os.PersistableBundle
import android.os.SystemClock
import com.smartqasa.view.Configuration
import com.smartqasa.view.ExtraPhoneSensors
import com.smartqasa.view.PhoneSensorChoices
import com.smartqasa.view.Product
import com.smartqasa.view.SettingsStore
import com.smartqasa.view.connection.HomeRoutes
import com.smartqasa.view.connection.Session
import com.smartqasa.view.connection.ViewError
import com.smartqasa.view.connection.ViewFailure
import com.smartqasa.view.connection.withDevice
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant

/** The live subscription owns short intervals. Android's persisted job provides
 * a network-constrained fallback without opening a second command channel. */
internal object SensorScheduler {
    const val JOB = 41727
    private data class Last(val id: String, val at: Long)
    private var last: Last? = null

    fun recorded(home: Configuration, now: Long = SystemClock.elapsedRealtime()) {
        last = home.installId?.let { Last(it, now) }
    }

    fun remaining(home: Configuration, plan: SensorPlan, charging: Boolean, now: Long): Long {
        val prior = last?.takeIf { it.id == home.installId && now >= it.at } ?: return 0L
        return (plan.frequency.interval(charging) - (now - prior.at)).coerceAtLeast(0L)
    }

    fun sync(context: Context, home: Configuration) {
        val app = context.applicationContext
        SensorPlan.retain(app, home)
        val enabled = SensorPlan.read(app, home).background
        val scheduler = app.getSystemService(JobScheduler::class.java) ?: return
        val pending = scheduler.getPendingJob(JOB)
        if (!enabled) {
            if (pending != null) scheduler.cancel(JOB)
            return
        }
        if (pending?.extras?.getString("id") == home.installId) return
        val job = JobInfo.Builder(JOB, ComponentName(app, SensorJob::class.java))
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            .setExtras(PersistableBundle().apply { putString("id", home.installId) })
            .setPersisted(true).setPeriodic(SensorFrequency.NORMAL_INTERVAL).build()
        runCatching { scheduler.schedule(job) }
    }

    suspend fun retained(context: Context, home: Configuration, secure: Boolean): Set<String>? {
        if (!home.reports || home.display.kiosk || Product.kiosk) return null
        return ExtraPhoneSensors.permitted(context, home.phoneSensors)
            .filterTo(mutableSetOf()) { secure || !PhoneSensorChoices.needsEncryption(it) }
    }

    fun finish(app: Context, home: Configuration, live: Configuration, plan: SensorPlan,
        secure: Boolean, trigger: String, selected: Set<String>?, raw: JSONObject): JSONObject? {
        if (!plan.background || SensorPlan.read(app, live) != plan || !home.sameDelivery(live) ||
            home.phoneSensors != live.phoneSensors || !live.reports) return null
        val sample = BackgroundReadings.recheck(app, live, secure, raw) ?: return null
        val retained = selected?.intersect(live.phoneSensors)
        if (retained != null) {
            val readings = sample.optJSONObject("phone_sensors") ?: JSONObject()
            for (key in readings.keys().asSequence().toList()) if (key !in retained) readings.remove(key)
            if (SensorPlan.PHONE_TRIGGER in retained) readings.put(SensorPlan.PHONE_TRIGGER, trigger)
            if (readings.length() > 0) sample.put("phone_sensors", readings) else sample.remove("phone_sensors")
        } else sample.remove("phone_sensors")
        sample.put("last_check_in", Instant.now().toString())
        return plan.fields(trigger).put("sample", sample).apply {
            if (retained != null) put("retain_phone_sensors", JSONArray(retained.sorted()))
        }
    }

    // Offline edits can leave Home Assistant with a smaller approved set. Only an
    // explicit invalid_report permits a retry. Never replay an ambiguous send.
    suspend fun send(config: JSONObject, valid: () -> Boolean, report: suspend (JSONObject) -> Boolean): Boolean {
        if (!valid()) return false
        if (report(JSONObject().put(SensorPlan.KEY, config))) return true
        val sample = config.getJSONObject("sample")
        if (!sample.has("phone_sensors") || !valid()) return false
        val reduced = JSONObject(config.toString())
        reduced.getJSONObject("sample").remove("phone_sensors")
        return report(JSONObject().put(SensorPlan.KEY, reduced))
    }

    suspend fun fallback(app: Context, home: Configuration) {
        val plan = SensorPlan.read(app, home)
        if (!plan.background || Delivery.hasSensorOwner(home)) return
        val store = SettingsStore(app)
        val routes = HomeRoutes(app, backgroundLocation = true)
        val network = routes.activeNetwork ?: return
        val site = routes.resolve(home, push = true) ?: return
        fun current(): Configuration {
            val live = checkNotNull(store.read())
            check(!Delivery.hasSensorOwner(home) && home.sameDelivery(live) && home.phoneSensors == live.phoneSensors &&
                SensorPlan.read(app, live) == plan && routes.activeNetwork == network)
            routes.check(live, site, push = true)
            return live
        }
        Session.guarded(home, site) { current() }.withDevice(app) { protocol ->
            if (!protocol.supportsSensorUpdates) return@withDevice
            val secure = !site.usesHttp
            val sample = BackgroundReadings.read(app, current(), secure) ?: return@withDevice
            val allowed = retained(app, current(), secure)
            val config = finish(app, home, current(), plan, secure, "periodic", allowed, sample) ?: return@withDevice
            val accepted = ConnectionPolicy.sample(app, home) {
                send(config, { current(); true }) { fields ->
                    try {
                        protocol.report(fields)
                        true
                    } catch (error: ViewFailure) {
                        if (error.reason != ViewError.INVALID_REPORT) throw error
                        false
                    }
                }
            }
            if (accepted) recorded(home)
        }
    }
}

class SensorJob : JobService() {
    private var task: Job? = null
    override fun onStartJob(params: JobParameters): Boolean {
        val saved = SettingsStore(this).read() ?: return false
        if (!saved.registered || params.extras.getString("id") != saved.installId ||
            !SensorPlan.read(this, saved).background || Delivery.hasSensorOwner(saved)) return false
        task = CoroutineScope(Dispatchers.Main).launch {
            try {
                withTimeoutOrNull(45_000) { SensorScheduler.fallback(applicationContext, saved) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Never enqueue a captured reading. Retry with a fresh sample next interval.
            } finally {
                if (task === coroutineContext[Job]) {
                    task = null
                    jobFinished(params, false)
                }
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        task?.cancel()
        task = null
        return false
    }
}
