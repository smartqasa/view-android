package com.smartqasa.view.health

import android.content.Context
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.PermissionController
import androidx.health.connect.client.aggregate.AggregateMetric
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.request.AggregateRequest
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.smartqasa.view.showPrivacyPolicy
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit
import kotlin.reflect.KClass
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Both the Health Connect app and Android's system Health permissions link here. */
class HealthPermissionsActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        showPrivacyPolicy().setOnDismissListener { finish() }
    }
}

/** One switch requests one record permission. Only explicitly selected fields can be shared. */
class HealthSensors(private val activity: AppCompatActivity) {
    private class Pending(val permission: String, val done: (Boolean) -> Unit)
    private var pending: Pending? = null
    private val permissions = activity.registerForActivityResult(
        PermissionController.createRequestPermissionResultContract()
    ) { result ->
        val request = pending ?: return@registerForActivityResult
        finishRequest(request.permission in result)
    }

    private fun finishRequest(granted: Boolean) {
        val request = pending ?: return
        pending = null
        request.done(granted)
    }

    fun request(key: String, done: (Boolean) -> Unit) {
        val permission = healthMetrics[key]?.permission
        if (permission == null || pending != null || !activity.started()) return done(false)
        pending = Pending(permission, done)
        activity.lifecycleScope.launch {
            val access = withContext(Dispatchers.IO) {
                val provider = connect(activity) ?: return@withContext null
                safely { permission in provider.permissions() }
            }
            if (access == null || !activity.started()) return@launch finishRequest(false)
            if (access) return@launch finishRequest(true)
            try {
                permissions.launch(setOf(permission))
            } catch (_: RuntimeException) {
                finishRequest(false)
            }
        }
    }

    companion object {
        val labels: Map<String, String> = healthMetrics.mapValues { it.value.label }

        fun available(context: Context): Boolean = try {
            HealthConnectClient.getSdkStatus(context) == HealthConnectClient.SDK_AVAILABLE
        } catch (_: RuntimeException) {
            false
        }

        suspend fun granted(context: Context, key: String): Boolean = key in granted(context, setOf(key))

        /** Permission check only, never reads a health record. */
        suspend fun granted(context: Context, keys: Set<String>): Set<String> {
            val selected = keys.intersect(labels.keys)
            if (selected.isEmpty()) return emptySet()
            val allowed = safely { connect(context)?.permissions() } ?: return emptySet()
            return selected.filterTo(mutableSetOf()) { healthMetrics.getValue(it).permission in allowed }
        }

        suspend fun read(context: Context, keys: Set<String>): Map<String, Any> {
            if (!context.started() || keys.none { it in labels }) return emptyMap()
            val provider = connect(context) ?: return emptyMap()
            return withTimeoutOrNull(5_000) {
                sampleHealth(provider, keys, ZonedDateTime.now()) { context.started() }
            }.orEmpty()
        }

        private fun connect(context: Context): HealthSource? = try {
            if (available(context)) AndroidHealth(HealthConnectClient.getOrCreate(context.applicationContext)) else null
        } catch (_: RuntimeException) {
            null
        }
    }
}

private fun Context.started() = (this as? LifecycleOwner)?.lifecycle?.currentState
    ?.isAtLeast(Lifecycle.State.STARTED) == true

private suspend inline fun <T> safely(block: () -> T): T? = try {
    currentCoroutineContext().ensureActive()
    block()
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (_: Exception) {
    // Provider unavailable, no permission, or a record that Android cannot return. Do not log data.
    null
}

internal interface HealthSource {
    suspend fun permissions(): Set<String>
    suspend fun latest(type: KClass<out Record>, period: TimeRangeFilter): Record?
    suspend fun totals(metrics: Set<AggregateMetric<*>>, period: TimeRangeFilter): Map<AggregateMetric<*>, Any>
}

private class AndroidHealth(private val client: HealthConnectClient) : HealthSource {
    override suspend fun permissions() = client.permissionController.getGrantedPermissions()

    override suspend fun latest(type: KClass<out Record>, period: TimeRangeFilter): Record? =
        client.readRecords(ReadRecordsRequest(type, period, ascendingOrder = false, pageSize = 1))
            .records.firstOrNull()

    override suspend fun totals(metrics: Set<AggregateMetric<*>>, period: TimeRangeFilter): Map<AggregateMetric<*>, Any> {
        val result = client.aggregate(AggregateRequest(metrics, period))
        return buildMap { for (metric in metrics) result[metric]?.let { put(metric, it) } }
    }
}

/** A single foreground snapshot. Share provider reads only within this call, e.g. multiple sleep fields. */
internal suspend fun sampleHealth(
    source: HealthSource, keys: Set<String>, now: ZonedDateTime, foreground: () -> Boolean,
): Map<String, Any> {
    if (!foreground() || keys.none { it in healthMetrics }) return emptyMap()
    val permissions = safely { source.permissions() } ?: return emptyMap()
    val selected = healthMetrics.filter { (key, metric) -> key in keys && metric.permission in permissions }
    if (selected.isEmpty() || !foreground()) return emptyMap()

    val today = now.toLocalDate()
    val totals = selected.values.mapNotNullTo(mutableSetOf()) { it.total }
    val daily = if (totals.isEmpty()) emptyMap() else safely {
        source.totals(totals, TimeRangeFilter.between(today.atStartOfDay(), today.plusDays(1).atStartOfDay()))
    }.orEmpty()
    val end = now.toInstant()
    val window = TimeRangeFilter.between(end.minus(30, ChronoUnit.DAYS), end)
    val records = mutableMapOf<KClass<out Record>, Record?>()
    val readings = mutableMapOf<String, Any>()
    for ((key, field) in selected) {
        if (!foreground()) return emptyMap()
        val raw = if (field.total != null) daily[field.total] else {
            if (!records.containsKey(field.type)) records[field.type] = safely { source.latest(field.type, window) }
            records[field.type]
        } ?: continue
        val value = safely { field.value(raw) } ?: continue
        if (value is String || value is Number && value.toDouble() in 0.0..1e10) readings[key] = value
    }
    if (readings.isEmpty() || !foreground()) return emptyMap()
    // Recheck after suspension so revocation during a batch also removes values already read.
    val allowed = safely { source.permissions() } ?: return emptyMap()
    if (!foreground()) return emptyMap()
    return readings.filterKeys { selected.getValue(it).permission in allowed }
}
