package com.smartqasa.view

import android.content.Context
import androidx.core.content.edit
import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.core.DisplayMode

data class Configuration(val dashboard: Dashboard, val display: DisplayMode)

class SettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences("view", Context.MODE_PRIVATE)

    fun read(): Configuration? {
        val home = Dashboard.forSetup(prefs.getString("address", null) ?: return null) ?: return null
        val brightness = prefs.getInt("brightness", 0).takeIf { it in 0..100 && it % 10 == 0 } ?: 0
        return Configuration(home, DisplayMode(
            kiosk = prefs.getBoolean("kiosk", false),
            keepAwake = prefs.getBoolean("awake", true),
            brightness = brightness,
        ))
    }

    fun save(config: Configuration) = prefs.edit {
        putString("address", config.dashboard.url)
        putBoolean("kiosk", config.display.kiosk)
        putBoolean("awake", config.display.keepAwake)
        putInt("brightness", config.display.brightness)
    }
}
