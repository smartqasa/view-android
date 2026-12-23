package com.smartqasa.view.mobile

import android.content.Context
import com.smartqasa.view.Configuration
import com.smartqasa.view.Product
import com.smartqasa.view.kiosk.Sound
import kotlinx.coroutines.CancellationException
import org.json.JSONObject
import java.time.Instant
import kotlin.math.roundToInt

/** Only a negotiated, confirmed per-device request can enter this path. Display text is never parsed. */
internal object NotificationCommands {
    private val receipt = Regex("[0-9a-f]{32}")
    private val deliveryFields = setOf("priority", "ttl", "confirmation")
    private val streams = mapOf(
        "music_stream" to Sound.MEDIA, "alarm_stream" to Sound.ALARM, "ring_stream" to Sound.RING,
        "call_stream" to Sound.CALL, "notification_stream" to Sound.NOTIFICATION,
        "system_stream" to Sound.SYSTEM, "dtmf_stream" to Sound.DTMF,
    )

    fun allowed(context: Context, home: Configuration): Boolean {
        val options = AlertOptions(context)
        return home.deliveryEnabled && options.enabled(home, "messages") && options.permitted()
    }

    suspend fun receive(context: Context, home: Configuration, event: JSONObject, foreground: Boolean,
        sensors: SensorSignals?, control: suspend (Request) -> Outcome): String {
        val result = try {
            execute(context, home, event, foreground, sensors, control)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: SecurityException) {
            Outcome.DENIED
        } catch (_: RuntimeException) {
            Outcome.FAILED
        }
        val status = when (result) {
            Outcome.APPLIED, Outcome.REQUESTED -> "command_accepted"
            Outcome.DENIED, Outcome.BUSY -> "blocked"
            Outcome.UNSUPPORTED -> "unsupported"
            else -> "failed"
        }
        DiagnosticHistory.record(context, home, "notification", status)
        return status
    }

    private suspend fun execute(context: Context, home: Configuration, event: JSONObject, foreground: Boolean,
        sensors: SensorSignals?, control: suspend (Request) -> Outcome): Outcome {
        if (event.opt("device_command") != true || event.opt("kind") != "notification" ||
            event.has("formatted") || event.has("stop_speech")) return Outcome.FAILED
        val id = event.opt("hass_confirm_id") as? String ?: return Outcome.FAILED
        if (!receipt.matches(id)) return Outcome.FAILED
        val data = event.optJSONObject("data") ?: return Outcome.FAILED
        val issued = event.opt("issued_at")
        val now = Instant.now().epochSecond
        val ttl = if (data.has("ttl")) data.opt("ttl") as? Int ?: return Outcome.FAILED else 0
        if (ttl !in 0..2_419_200 || issued !is Long && issued !is Int ||
            (issued as Number).toLong() !in (now - (if (ttl > 0) minOf(ttl, 30) else 30))..(now + 10))
            return Outcome.FAILED
        if (!allowed(context, home)) return Outcome.DENIED
        val keys = data.keys().asSequence().toSet() - deliveryFields
        val command = data.opt("command")
        suspend fun tablet(request: Request): Outcome {
            if (!Product.kiosk || !home.display.kiosk) return Outcome.UNSUPPORTED
            if (!foreground || !home.reports || !request.allowed(home)) return Outcome.DENIED
            return control(request)
        }
        return when (event.opt("message")) {
            "command_update_sensors" -> {
                if (keys.isNotEmpty()) return Outcome.FAILED
                if (sensors == null) return Outcome.UNSUPPORTED
                if (sensors.applyCommand(context, home, SensorCommand(null), foreground)) Outcome.REQUESTED
                else Outcome.DENIED
            }
            "request_location_update" -> {
                if (keys.isNotEmpty()) return Outcome.FAILED
                Tracking.requestFromNotification(context, home, foreground)
            }
            "command_high_accuracy_mode" -> {
                val expected = if (command == "high_accuracy_set_update_interval")
                    setOf("command", "high_accuracy_update_interval") else setOf("command")
                if (keys != expected) return Outcome.FAILED
                Tracking.companion(context, home, data, foreground)
            }
            "command_persistent_connection" -> {
                if (keys != setOf("persistent")) return Outcome.FAILED
                ConnectionPolicy.companion(context, home, data)
            }
            "command_volume_level" -> {
                if (keys != setOf("command", "media_stream") || command !is Int) return Outcome.FAILED
                val sound = streams[data.opt("media_stream") as? String] ?: return Outcome.UNSUPPORTED
                // Companion volumes are Android indices. Levels.apply clamps to the actual stream range.
                tablet(Request(Command.VOLUME, id, command.coerceAtLeast(0), sound, volumeSteps = true))
            }
            "command_screen_brightness_level" -> {
                if (keys != setOf("command") || command !is Int || command !in 0..255) return Outcome.FAILED
                // Zero in View's slider means "follow Android", not the darkest level.
                val percent = (command * 100.0 / 255).roundToInt().coerceAtLeast(1)
                tablet(Request(Command.BRIGHTNESS, id, percent))
            }
            "command_screen_on" -> {
                if (keys.isNotEmpty() && (keys != setOf("command") || command != "keep_screen_on"))
                    return Outcome.FAILED
                tablet(Request(Command.SCREEN_ON, id, if (command == "keep_screen_on") 1 else null))
            }
            else -> Outcome.UNSUPPORTED
        }
    }
}
