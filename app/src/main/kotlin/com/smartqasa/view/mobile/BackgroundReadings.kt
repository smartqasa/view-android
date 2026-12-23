package com.smartqasa.view.mobile

import android.content.Context
import android.os.PowerManager
import com.smartqasa.view.Configuration
import com.smartqasa.view.ExtraPhoneSensors
import com.smartqasa.view.PhoneSensorChoices
import com.smartqasa.view.Product
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * A fresh, partial sample. Never send the foreground Status here. Its display,
 * maintenance and update flags would make a background device look controllable.
 * An omitted reading has no new observation or timestamp.
 */
internal object BackgroundReadings {
    private fun authorized(home: Configuration, secure: Boolean) =
        home.deliveryEnabled && home.reports && (secure || home.localAccess)

    private fun permitted(app: Context, home: Configuration, secure: Boolean, key: String) =
        !Product.kiosk && !home.display.kiosk && key in home.phoneSensors &&
            (secure || !PhoneSensorChoices.needsEncryption(key)) &&
            (key in PhoneSensorChoices.keys || ExtraPhoneSensors.backgroundAllowed(app, key))

    suspend fun read(context: Context, home: Configuration, secure: Boolean): JSONObject? {
        if (!authorized(home, secure)) return null
        val app = context.applicationContext
        return withContext(Dispatchers.IO) {
            val sample = JSONObject()
            val (level, charging) = batteryStatus(app)
            level?.let { sample.put("battery_level", it) }
            charging?.let { sample.put("charging", it) }
            runCatching { app.getSystemService(PowerManager::class.java).isInteractive }
                .getOrNull()?.let { sample.put("interactive", it) }

            val selected = home.phoneSensors.filterTo(mutableSetOf()) { permitted(app, home, secure, it) }
            if (selected.isNotEmpty()) {
                val values = PhoneSensors.read(app, selected.intersect(PhoneSensorChoices.keys)) +
                    ExtraPhoneSensors.background(app, home, selected)
                val phone = JSONObject()
                for ((key, value) in values) {
                    diagnosticValue(value)?.let { phone.put(key, it) }
                }
                if (phone.length() > 0) sample.put("phone_sensors", phone)
            }
            recheck(app, home, secure, sample)
        }
    }

    /** The sender also checks registration and local background consent just before delivery. */
    fun recheck(context: Context, home: Configuration, secure: Boolean, sample: JSONObject): JSONObject? {
        if (!authorized(home, secure)) return null
        val app = context.applicationContext
        sample.optJSONObject("phone_sensors")?.let { phone ->
            for (key in phone.keys().asSequence().toList()) {
                if (!permitted(app, home, secure, key)) phone.remove(key)
            }
            if (phone.length() == 0) sample.remove("phone_sensors")
        }
        return sample.takeIf { it.length() > 0 }
    }
}
