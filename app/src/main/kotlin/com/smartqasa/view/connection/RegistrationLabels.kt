package com.smartqasa.view.connection

import android.content.Context
import android.os.Build
import android.provider.Settings
import androidx.core.content.edit
import com.smartqasa.view.Configuration
import com.smartqasa.view.R
import com.smartqasa.view.SettingsStore
import java.net.URI
import org.json.JSONObject

/** Use the same single-line, 60-character rule as the registration form. */
internal fun registrationLabel(value: String?): String? = phoneDeviceName("") { value }.ifBlank { null }

/** A single local display record. No registration or Home Assistant names are changed. */
internal class RegistrationLabels(context: Context) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("view", Context.MODE_PRIVATE)
    private val store = SettingsStore(app)

    data class Names(val serverName: String, val deviceName: String)

    private fun saved(home: Configuration): JSONObject? {
        val id = home.installId ?: return null
        if (!home.registered || store.revoked(id)) return null
        val raw = prefs.getString(KEY, null) ?: return null
        return runCatching { JSONObject(raw) }.getOrNull()?.takeIf {
            it.opt("origin") == home.dashboard.origin && it.opt("id") == id
        }
    }

    fun save(home: Configuration, grant: Grant?, deviceName: String?) {
        if (!home.registered) {
            prefs.edit { remove(KEY) }
            return
        }
        val id = checkNotNull(home.installId)
        if (store.revoked(id)) return
        val labels = saved(home) ?: JSONObject().put("origin", home.dashboard.origin).put("id", id)
        registrationLabel(grant?.serverName)?.let { labels.put("server", it) }
        registrationLabel(deviceName)?.let { labels.put("device", it) }
        prefs.edit { putString(KEY, labels.toString()) }
    }

    fun read(home: Configuration): Names {
        val labels = saved(home)
        val server = registrationLabel(labels?.opt("server") as? String) ?: run {
            val local = if (home.dashboard.local) internalUrl(home.internalOrigin) else null
            URI((local ?: home.dashboard).origin).host
        }
        val device = registrationLabel(labels?.opt("device") as? String) ?: phoneDeviceName(Build.MODEL.orEmpty()) {
            Settings.Global.getString(app.contentResolver, Settings.Global.DEVICE_NAME)
        }.ifBlank { app.getString(R.string.app_name) }
        return Names(server, device)
    }

    private companion object { const val KEY = "registrationLabels" }
}
