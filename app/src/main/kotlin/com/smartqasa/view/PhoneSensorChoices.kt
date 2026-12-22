package com.smartqasa.view

/** Stable 0.4.3 choices, plus the expanded phone-only catalog on newer homes. */
internal object PhoneSensorChoices {
    val groups = mapOf(
        R.string.phone_wifi to mapOf(
            "phone_wifi_enabled" to R.string.phone_wifi_enabled,
            "phone_wifi_connected" to R.string.phone_wifi_connected,
            "phone_wifi_signal" to R.string.phone_wifi_signal,
            "phone_wifi_frequency" to R.string.phone_wifi_frequency,
            "phone_wifi_link_speed" to R.string.phone_wifi_link_speed,
        ),
        R.string.phone_screen to mapOf(
            "phone_screen_brightness" to R.string.phone_screen_brightness,
            "phone_brightness_auto" to R.string.phone_brightness_auto,
            "phone_screen_timeout" to R.string.phone_screen_timeout,
            "phone_rotation_auto" to R.string.phone_rotation_auto,
        ),
        R.string.phone_sound to mapOf(
            "phone_volume_media" to R.string.phone_volume_media,
            "phone_volume_alarm" to R.string.phone_volume_alarm,
            "phone_volume_notification" to R.string.phone_volume_notification,
            "phone_volume_ring" to R.string.phone_volume_ring,
            "phone_volume_call" to R.string.phone_volume_call,
            "phone_volume_system" to R.string.phone_volume_system,
            "phone_ringer_mode" to R.string.phone_ringer_mode,
            "phone_music_active" to R.string.phone_music_active,
        ),
        R.string.phone_power to mapOf(
            "phone_battery_state" to R.string.phone_battery_state,
            "phone_charger_type" to R.string.phone_charger_type,
            "phone_battery_temperature" to R.string.phone_battery_temperature,
            "phone_power_save" to R.string.phone_power_save,
        ),
    )
    val keys = groups.values.flatMap { it.keys }.toSet()
    val allKeys by lazy { keys + ExtraPhoneSensors.keys }

    fun supported(selected: Set<String>, expanded: Boolean) = selected.intersect(if (expanded) allKeys else keys)
    // Keep sensitive optional phone data on the home's encrypted connection. This never
    // changes the WebView's LAN preference or the delivery policy for a tablet.
    fun needsEncryption(key: String) = key.startsWith("health_connect_") ||
        key.startsWith("phone_sleep_") || key.startsWith("phone_car_") || key in sensitiveChoices
    private val sensitiveChoices = setOf("phone_detected_activity", "phone_steps", "phone_geocoded_location",
        "phone_last_used_app", "phone_last_notification", "phone_last_removed_notification",
        "phone_active_notification_count", "phone_media_session", "phone_wifi_bssid",
        "phone_wifi_connection", "phone_public_ip", "phone_wifi_ip_address", "phone_ipv6_addresses",
        "phone_phone_state", "phone_bluetooth_connection")
}
