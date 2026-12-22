package com.smartqasa.view.sensors

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.car.app.connection.CarConnection
import androidx.lifecycle.LiveData
import androidx.lifecycle.Observer
import com.google.android.gms.location.ActivityRecognition
import com.google.android.gms.location.ActivityRecognitionResult
import com.google.android.gms.location.DetectedActivity
import com.google.android.gms.location.SleepClassifyEvent
import com.google.android.gms.location.SleepSegmentEvent
import com.google.android.gms.location.SleepSegmentRequest
import java.util.UUID

internal class TravelSensors(private val activity: AppCompatActivity) {
    private var pending: ((Boolean) -> Unit)? = null
    private val permission = activity.registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        val done = pending
        pending = null
        done?.invoke(it)
    }

    fun request(key: String, done: (Boolean) -> Unit) {
        if (key !in keys || pending != null) return done(false)
        if (key in granted(activity, setOf(key))) return done(true)
        val needed = required(key) ?: return done(false)
        pending = done
        try {
            permission.launch(needed)
        } catch (_: RuntimeException) {
            pending = null
            done(false)
        }
    }

    companion object {
        val movements = mapOf(
            "phone_detected_activity" to "Detected activity",
            "phone_sleep_confidence" to "Sleep confidence",
            "phone_sleep_segment" to "Last sleep segment",
        )
        val car = mapOf(
            "phone_android_auto" to "Android Auto connected",
            "phone_car_name" to "Car name",
            "phone_car_battery" to "Car battery",
            "phone_car_charging" to "Car charge port connected",
            "phone_car_ev_connector" to "Car EV connector type",
            "phone_car_fuel" to "Car fuel",
            "phone_car_fuel_type" to "Car fuel type",
            "phone_car_odometer" to "Car odometer",
            "phone_car_range" to "Car range remaining",
            "phone_car_speed" to "Car speed",
        )
        val groups = mapOf("Activity and sleep" to movements, "Android Auto" to car)
        val keys = movements.keys + car.keys
        fun required(key: String) = when (key) {
            in movements -> if (Build.VERSION.SDK_INT >= 29) Manifest.permission.ACTIVITY_RECOGNITION else null
            "phone_car_speed" -> "com.google.android.gms.permission.CAR_SPEED"
            "phone_car_odometer" -> "com.google.android.gms.permission.CAR_MILEAGE"
            "phone_car_name", "phone_android_auto" -> null
            in car -> "com.google.android.gms.permission.CAR_FUEL"
            else -> null
        }

        fun granted(context: Context, selected: Set<String>) = selected.intersect(keys).filterTo(mutableSetOf()) { key ->
            required(key)?.let { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED } ?: true
        }
    }
}

/** Explicit target for Play services. No active foreground selection means no event consumer. */
internal class MovementReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val key = intent.action ?: return
        subscriptions[key]?.invoke(intent)
    }

    companion object {
        internal val subscriptions = mutableMapOf<String, (Intent) -> Unit>()
    }
}

internal class TravelWindow(private val activity: AppCompatActivity) {
    private var active = emptySet<String>()
    private val values = mutableMapOf<String, Any>()
    private val stop = mutableListOf<() -> Unit>()
    private var car: VehicleReadings? = null

    fun close() {
        stop.forEach { runCatching(it) }
        stop.clear()
        car?.close()
        car = null
        active = emptySet()
        values.clear()
    }

    fun read(selection: Set<String>): Map<String, Any> {
        val chosen = TravelSensors.granted(activity, selection)
        if (active != chosen) {
            close()
            active = chosen
            if ("phone_android_auto" in chosen) runCatching { watchConnection(CarConnection(activity).type) }
            if (chosen.any { it != "phone_android_auto" && it in TravelSensors.car })
                car = VehicleReadings(chosen.intersect(TravelSensors.car.keys))
            if ("phone_detected_activity" in chosen) subscribe(false)
            if (chosen.any { it.startsWith("phone_sleep_") }) subscribe(true)
        }
        return values + car?.values.orEmpty()
    }

    private fun watchConnection(connection: LiveData<Int>) {
        val observer = Observer<Int> { type ->
            values["phone_android_auto"] = type == CarConnection.CONNECTION_TYPE_PROJECTION
        }
        connection.observe(activity, observer)
        stop += { connection.removeObserver(observer) }
    }

    // Permissions are checked in read(), including after an Android settings change.
    @SuppressLint("MissingPermission")
    private fun subscribe(sleep: Boolean) {
        val key = "com.smartqasa.view.event." + UUID.randomUUID()
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
        val callback = PendingIntent.getBroadcast(activity, 0, Intent(activity, MovementReceiver::class.java)
            .setAction(key).setPackage(activity.packageName), flags)
        try {
            val client = ActivityRecognition.getClient(activity)
            MovementReceiver.subscriptions[key] = { event ->
                if (sleep) sleepData(event) else ActivityRecognitionResult.extractResult(event)
                    ?.mostProbableActivity?.type?.let { values["phone_detected_activity"] = activityName(it) }
            }
            if (sleep) {
                val kind = when {
                    "phone_sleep_confidence" !in active -> SleepSegmentRequest.SEGMENT_EVENTS_ONLY
                    "phone_sleep_segment" !in active -> SleepSegmentRequest.CLASSIFY_EVENTS_ONLY
                    else -> SleepSegmentRequest.SEGMENT_AND_CLASSIFY_EVENTS
                }
                client.requestSleepSegmentUpdates(callback, SleepSegmentRequest(kind))
            } else client.requestActivityUpdates(30_000L, callback)
            stop += {
                MovementReceiver.subscriptions.remove(key)
                try {
                    if (sleep) client.removeSleepSegmentUpdates(callback) else client.removeActivityUpdates(callback)
                } finally { callback.cancel() }
            }
        } catch (_: RuntimeException) {
            MovementReceiver.subscriptions.remove(key)
            callback.cancel()
        }
    }

    private fun sleepData(intent: Intent) {
        if ("phone_sleep_confidence" in active && SleepClassifyEvent.hasEvents(intent))
            SleepClassifyEvent.extractEvents(intent).maxByOrNull { it.timestampMillis }?.confidence
                ?.takeIf { it in 0..100 }?.let { values["phone_sleep_confidence"] = it }
        if ("phone_sleep_segment" in active && SleepSegmentEvent.hasEvents(intent))
            SleepSegmentEvent.extractEvents(intent).filter { it.status == SleepSegmentEvent.STATUS_SUCCESSFUL }
                .maxByOrNull { it.endTimeMillis }?.segmentDurationMillis?.takeIf { it >= 0 }
                ?.let { values["phone_sleep_segment"] = it / 60_000.0 }
    }

    companion object {
        fun activityName(type: Int) = when (type) {
            DetectedActivity.WALKING -> "walking"
            DetectedActivity.STILL -> "still"
            DetectedActivity.IN_VEHICLE -> "in_vehicle"
            DetectedActivity.ON_BICYCLE -> "on_bicycle"
            DetectedActivity.ON_FOOT -> "on_foot"
            DetectedActivity.TILTING -> "tilting"
            DetectedActivity.RUNNING -> "running"
            else -> "unknown"
        }
    }
}
