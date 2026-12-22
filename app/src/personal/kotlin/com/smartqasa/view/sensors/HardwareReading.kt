package com.smartqasa.view.sensors

import android.annotation.SuppressLint
import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.CompletableDeferred

internal object HardwareReading {
    @SuppressLint("MissingPermission") // Caller checks ACTIVITY_RECOGNITION for the step counter.
    suspend fun sample(context: Context, key: String): Any? {
        val type = when (key) {
            "phone_steps" -> Sensor.TYPE_STEP_COUNTER
            "phone_light" -> Sensor.TYPE_LIGHT
            "phone_pressure" -> Sensor.TYPE_PRESSURE
            "phone_proximity" -> Sensor.TYPE_PROXIMITY
            "phone_hinge_status" -> if (Build.VERSION.SDK_INT >= 30) Sensor.TYPE_HINGE_ANGLE else return null
            else -> return null
        }
        val manager = context.getSystemService(SensorManager::class.java)
        val sensor = manager.getDefaultSensor(type) ?: return null
        val value = CompletableDeferred<Float>()
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                event.values.firstOrNull()?.let { value.complete(it) }
            }
            override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) = Unit
        }
        if (!manager.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_NORMAL,
                Handler(Looper.getMainLooper()))) return null
        return try { normalize(key, value.await()) } finally { manager.unregisterListener(listener) }
    }

    internal fun normalize(key: String, reading: Float): Any? {
        if (!reading.isFinite() || reading < 0) return null
        return when (key) {
            "phone_light" -> reading.takeIf { it <= 1e7 }
            "phone_pressure" -> reading.takeIf { it <= 10000 }
            "phone_proximity" -> reading.takeIf { it <= 100000 }
            "phone_steps" -> reading.toLong().takeIf { it <= Int.MAX_VALUE }?.toInt()
            "phone_hinge_status" -> when {
                reading <= 5 -> "closed"
                reading < 175 -> "partially_open"
                reading <= 360 -> "open"
                else -> null
            }
            else -> null
        }
    }
}
