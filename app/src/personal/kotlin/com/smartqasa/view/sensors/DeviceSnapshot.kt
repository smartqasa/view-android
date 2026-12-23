package com.smartqasa.view.sensors

import android.app.AlarmManager
import android.app.KeyguardManager
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.LauncherApps
import android.content.res.Configuration
import android.hardware.display.DisplayManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.nfc.NfcAdapter
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import android.os.Process
import android.os.StatFs
import android.os.SystemClock
import android.os.UserManager
import android.view.Display
import android.view.Surface
import android.view.WindowManager
import java.io.File
import java.time.Instant
import java.time.ZoneId
import kotlin.math.roundToInt

/** One status sample, with lazy system lookups shared only by the selected rows. */
internal class DeviceSnapshot(
    private val context: Context,
    private val window: SensorWindow?,
    private val epoch: Long,
) {
    private val app by lazy { AppReadings(context, window) }
    private val radio by lazy { RadioReadings(context) }
    private val audio by lazy { context.getSystemService(AudioManager::class.java) }
    private val keyguard by lazy { context.getSystemService(KeyguardManager::class.java) }
    private val battery by lazy { context.getSystemService(BatteryManager::class.java) }
    private val power by lazy {
        context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            ?.takeIf { it.getBooleanExtra(BatteryManager.EXTRA_PRESENT, true) }
    }

    @Suppress("DEPRECATION")
    suspend fun value(key: String): Any? = when (key) {
        "phone_battery_health" -> when (power?.getIntExtra(BatteryManager.EXTRA_HEALTH, -1)) {
            BatteryManager.BATTERY_HEALTH_GOOD -> "good"
            BatteryManager.BATTERY_HEALTH_OVERHEAT -> "overheat"
            BatteryManager.BATTERY_HEALTH_DEAD -> "dead"
            BatteryManager.BATTERY_HEALTH_OVER_VOLTAGE -> "over_voltage"
            BatteryManager.BATTERY_HEALTH_UNSPECIFIED_FAILURE -> "unspecified_failure"
            BatteryManager.BATTERY_HEALTH_COLD -> "cold"
            else -> null
        }
        "phone_battery_cycle_count" -> if (Build.VERSION.SDK_INT >= 34)
            power?.getIntExtra(BatteryManager.EXTRA_CYCLE_COUNT, -1)?.takeIf { it >= 0 } else null
        "phone_battery_power" -> watts(
            power?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -1) ?: -1,
            battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW),
        )
        "phone_remaining_charge_time" -> if (Build.VERSION.SDK_INT >= 28 && battery.isCharging)
            battery.computeChargeTimeRemaining().takeIf { it >= 0 }?.div(1000L)
                ?.takeIf { it <= Int.MAX_VALUE }?.toInt() else null
        "phone_internal_storage" -> freePercent(Environment.getDataDirectory())
        "phone_external_storage" -> context.getExternalFilesDirs(null).filterNotNull()
            .firstOrNull { Environment.isExternalStorageRemovable(it) &&
                Environment.getExternalStorageState(it) == Environment.MEDIA_MOUNTED }?.let(::freePercent)
        "phone_public_ip", "phone_geocoded_location" -> window?.lookup(context, key, epoch)
        "phone_bluetooth_state", "phone_bluetooth_connection", "phone_beacon_monitor", "phone_ble_transmitter" ->
            BluetoothReadings.value(context, key)
        "phone_nfc_state" -> NfcAdapter.getDefaultAdapter(context)?.isEnabled
        "phone_hinge_status", "phone_light", "phone_pressure", "phone_proximity", "phone_steps" ->
            HardwareReading.sample(context, key)
        "phone_screen_orientation" -> when (context.resources.configuration.orientation) {
            Configuration.ORIENTATION_PORTRAIT -> "portrait"
            Configuration.ORIENTATION_LANDSCAPE -> "landscape"
            else -> null
        }
        "phone_screen_rotation" -> when (if (window != null)
            context.getSystemService(WindowManager::class.java).defaultDisplay.rotation else
            context.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)?.rotation) {
            Surface.ROTATION_0 -> 0
            Surface.ROTATION_90 -> 90
            Surface.ROTATION_180 -> 180
            Surface.ROTATION_270 -> 270
            else -> null
        }
        "phone_accent_color" -> if (Build.VERSION.SDK_INT >= 31) hex(android.R.color.system_accent1_500) else null
        "phone_tonal_palette" -> if (Build.VERSION.SDK_INT >= 31) listOf(
            android.R.color.system_accent1_500, android.R.color.system_accent2_500,
            android.R.color.system_accent3_500, android.R.color.system_neutral1_500,
            android.R.color.system_neutral2_500,
        ).joinToString(", ", transform = ::hex) else null
        "phone_audio_mode" -> when (audio.mode) {
            AudioManager.MODE_NORMAL -> "normal"
            AudioManager.MODE_RINGTONE -> "ringtone"
            AudioManager.MODE_IN_CALL -> "in_call"
            AudioManager.MODE_IN_COMMUNICATION -> "in_communication"
            AudioManager.MODE_CALL_SCREENING -> "call_screening"
            AudioManager.MODE_CALL_REDIRECT -> "call_redirect"
            AudioManager.MODE_COMMUNICATION_REDIRECT -> "communication_redirect"
            AudioManager.MODE_ASSISTANT_CONVERSATION -> "assistant_conversation"
            else -> null
        }
        "phone_headphones" -> audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any {
            it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET || it.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                it.type == AudioDeviceInfo.TYPE_USB_HEADSET || it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                (Build.VERSION.SDK_INT >= 31 && it.type == AudioDeviceInfo.TYPE_BLE_HEADSET)
        }
        "phone_speakerphone" -> if (Build.VERSION.SDK_INT >= 31)
            audio.communicationDevice?.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER else audio.isSpeakerphoneOn
        "phone_mic_muted" -> audio.isMicrophoneMute
        "phone_do_not_disturb" -> when (context.getSystemService(NotificationManager::class.java).currentInterruptionFilter) {
            NotificationManager.INTERRUPTION_FILTER_ALL -> "off"
            NotificationManager.INTERRUPTION_FILTER_ALARMS -> "alarms_only"
            NotificationManager.INTERRUPTION_FILTER_PRIORITY -> "priority_only"
            NotificationManager.INTERRUPTION_FILTER_NONE -> "total_silence"
            else -> null
        }
        "phone_next_alarm" -> context.getSystemService(AlarmManager::class.java).nextAlarmClock?.triggerTime
            ?.takeIf { it > System.currentTimeMillis() }?.let { Instant.ofEpochMilli(it).toString() }
        "phone_volume_accessibility" -> volume(AudioManager.STREAM_ACCESSIBILITY)
        "phone_volume_dtmf" -> volume(AudioManager.STREAM_DTMF)
        "phone_volume_assistant" -> if (Build.VERSION.SDK_INT >= 37) volume(AudioManager.STREAM_ASSISTANT) else null
        "phone_os_version" -> Build.VERSION.RELEASE
        "phone_security_patch" -> Build.VERSION.SECURITY_PATCH
        "phone_current_time_zone" -> ZoneId.systemDefault().id
        "phone_last_reboot" -> Instant.ofEpochSecond((System.currentTimeMillis() - SystemClock.elapsedRealtime()) / 1000).toString()
        "phone_device_locked" -> keyguard.isDeviceLocked
        "phone_device_secure" -> keyguard.isDeviceSecure
        "phone_keyguard_locked" -> keyguard.isKeyguardLocked
        "phone_keyguard_secure" -> keyguard.isKeyguardSecure
        "phone_doze" -> context.getSystemService(PowerManager::class.java).isDeviceIdleMode
        "phone_work_profile" -> {
            val users = context.getSystemService(UserManager::class.java)
            if (Build.VERSION.SDK_INT >= 30 && users.isManagedProfile) true else users.userProfiles.firstOrNull { profile ->
                profile != Process.myUserHandle() && (Build.VERSION.SDK_INT < 35 ||
                    context.getSystemService(LauncherApps::class.java).getLauncherUserInfo(profile)?.userType ==
                        UserManager.USER_TYPE_PROFILE_MANAGED)
            }?.let { !users.isQuietModeEnabled(it) }
        }
        in DeviceSensors.groups.getValue("Network and location"), in DeviceSensors.groups.getValue("Cellular") ->
            radio.value(key)
        else -> app.value(key)
    }

    private fun volume(stream: Int): Int? {
        val max = audio.getStreamMaxVolume(stream).takeIf { it > 0 } ?: return null
        return audio.getStreamVolume(stream).takeIf { it in 0..max }?.let { (100.0 * it / max).roundToInt() }
    }

    private fun hex(@androidx.annotation.ColorRes id: Int) = "#%06X".format(context.getColor(id) and 0xffffff)

    private fun freePercent(path: File): Double? {
        val stats = StatFs(path.path)
        return percent(stats.availableBytes, stats.totalBytes)
    }

    companion object {
        internal fun percent(available: Long, total: Long): Double? {
            if (total <= 0 || available !in 0..total) return null
            return (10000.0 * available / total).roundToInt() / 100.0
        }

        internal fun watts(millivolts: Int, microamps: Int): Double? {
            if (millivolts <= 0 || microamps == Int.MIN_VALUE) return null
            val watts = millivolts * microamps.toDouble() / 1e9
            return watts.takeIf { it in -1000.0..1000.0 }?.let { (it * 1000).roundToInt() / 1000.0 }
        }
    }
}
