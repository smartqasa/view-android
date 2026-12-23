package com.smartqasa.view

import android.content.Context
import android.os.SystemClock
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import com.smartqasa.view.health.HealthSensors
import com.smartqasa.view.mobile.Tracking
import com.smartqasa.view.mobile.TrackingState
import com.smartqasa.view.sensors.DeviceSensors
import com.smartqasa.view.sensors.TravelSensors
import com.smartqasa.view.sensors.TravelWindow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Android grants are independent of this home's selections. Never prompt from a report. */
internal class ExtraPhoneSensors(private val activity: AppCompatActivity) {
    private val health = HealthSensors(activity)
    private val device = DeviceSensors(activity)
    private val travel = TravelSensors(activity)

    fun request(key: String, done: (Boolean) -> Unit) = when (key) {
        in HealthSensors.labels -> health.request(key, done)
        in TravelSensors.keys -> travel.request(key, done)
        in accuracy -> done(true)
        in PhoneSensorChoices.keys -> done(true)
        else -> device.request(key, done)
    }

    fun hint(group: String) = when (group) {
        "Health Connect" -> if (HealthSensors.available(activity)) R.string.sensor_health else R.string.sensor_health_missing
        "Android Auto" -> R.string.sensor_car
        "Activity and sleep" -> R.string.sensor_activity
        "Apps and notifications" -> R.string.sensor_apps
        "Network and location" -> R.string.sensor_network
        "Location accuracy" -> R.string.sensor_accuracy
        else -> 0
    }

    companion object {
        val accuracy = mapOf(
            "phone_high_accuracy_mode" to "High accuracy mode",
            "phone_high_accuracy_update_interval" to "High accuracy update interval",
        )
        val groups = linkedMapOf("Health Connect" to HealthSensors.labels, "Location accuracy" to accuracy) +
            TravelSensors.groups + DeviceSensors.groups
        val keys = groups.values.flatMap { it.keys }.toSet()

        fun backgroundAllowed(context: Context, key: String) =
            key in accuracy || DeviceSensors.backgroundAllowed(context, key)

        suspend fun background(context: Context, home: Configuration, selected: Set<String>): Map<String, Any> {
            return DeviceSensors.background(context, selected) + accuracyStatus(context, home, selected)
        }

        fun accuracyStatus(context: Context, home: Configuration, selected: Set<String>): Map<String, Any> {
            if (selected.none { it in accuracy }) return emptyMap()
            val state = TrackingState(context, home)
            return mapOf("phone_high_accuracy_mode" to Tracking.active(state).isNotEmpty(),
                "phone_high_accuracy_update_interval" to state.interval).filterKeys { it in selected }
        }

        suspend fun permitted(context: Context, selected: Set<String>): Set<String> {
            val original = selected.intersect(PhoneSensorChoices.keys + accuracy.keys)
            if (original == selected) return original
            return withContext(Dispatchers.IO) {
                val medical = withTimeoutOrNull(2_000) { HealthSensors.granted(context, selected) }.orEmpty()
                original + medical + DeviceSensors.granted(context, selected) + TravelSensors.granted(context, selected)
            }
        }
    }
}

/** One authenticated foreground subscription. No values survive a change of registration. */
internal class PhoneSession(private val activity: AppCompatActivity) {
    private var selection = emptySet<String>()
    private var registration: String? = null
    private var generation = 0L
    private var medical = emptyMap<String, Any>()
    private var nextHealth = 0L
    private val travel = TravelWindow(activity)

    fun close() {
        generation++
        travel.close()
        if (selection.isNotEmpty()) DeviceSensors.clear()
        selection = emptySet()
        medical = emptyMap()
        registration = null
        nextHealth = 0L
    }

    suspend fun read(home: Configuration, secure: Boolean): Map<String, Any?> {
        if (!home.registered || !home.reports || home.display.kiosk ||
            !activity.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            close()
            return emptyMap()
        }
        val selected = home.phoneSensors.intersect(ExtraPhoneSensors.keys)
        val permitted = if (TrackingState(activity, home).exact) selected else selected - "phone_geocoded_location"
        val chosen = if (secure) permitted else permitted.filterNotTo(mutableSetOf(), PhoneSensorChoices::needsEncryption)
        if (registration != home.installId || chosen != selection) {
            close()
            registration = home.installId
            selection = chosen
        }
        if (chosen.isEmpty()) return selected.associateWith { null }
        val current = generation
        val values = coroutineScope {
            val device = async {
                if (current == generation) DeviceSensors.read(activity, chosen) else emptyMap()
            }
            val movement = travel.read(chosen)
            val now = SystemClock.elapsedRealtime()
            if (current == generation && now >= nextHealth && chosen.any { it in HealthSensors.labels }) {
                val sample = withContext(Dispatchers.IO) { HealthSensors.read(activity, chosen) }
                if (current == generation) {
                    medical = sample
                    nextHealth = now + 240_000L
                }
            }
            movement + device.await() + ExtraPhoneSensors.accuracyStatus(activity, home, chosen)
        }
        val allowed = ExtraPhoneSensors.permitted(activity, chosen)
        if (current != generation) return emptyMap()
        DeviceSensors.retain(allowed)
        medical = medical.filterKeys { it in allowed }
        return selected.associateWith { if (it in allowed) medical[it] ?: values[it] else null }
    }
}
