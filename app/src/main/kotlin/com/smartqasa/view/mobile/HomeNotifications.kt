package com.smartqasa.view.mobile

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import androidx.core.graphics.toColorInt
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.SystemClock
import com.smartqasa.view.Configuration
import com.smartqasa.view.MainActivity
import com.smartqasa.view.NotificationNavigation
import com.smartqasa.view.R
import com.smartqasa.view.SettingsStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONObject

/** Advanced delivery is opt-in at the sender (a data object) and recipient.
 * A plain notify.send_message cannot speak, clear alerts or run a command. */
internal object HomeNotifications {
    private const val CUSTOM = "view.alert."
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val loading = mutableMapOf<String, Job>()
    // The engine holds only the application context, never an Activity or a Service.
    @Suppress("StaticFieldLeak")
    private var speech: NotificationSpeech? = null

    fun stopSpeech() {
        speech?.close()
        speech = null
    }

    fun clear(context: Context) {
        stopSpeech()
        loading.values.toList().forEach { it.cancel() }
        loading.clear()
        NotificationLedger.clear(context)
    }

    fun receive(context: Context, home: Configuration, event: JSONObject): String =
        deliver(context, home, event).also { DiagnosticHistory.record(context, home, "notification", it) }

    private fun deliver(context: Context, home: Configuration, event: JSONObject): String {
        val app = context.applicationContext
        val options = AlertOptions(app)
        if (!home.deliveryEnabled || !options.enabled(home, "messages") || !options.permitted()) return "blocked"
        if (event.opt("kind") != "notification") return "failed"
        val data = event.optJSONObject("data") ?: return "failed"
        val message = (event.opt("message") as? String)?.takeIf { it.isNotBlank() } ?: return "failed"
        val receipt = (event.opt("hass_confirm_id") as? String)?.takeIf { it.matches(Regex("[0-9a-f]{32}")) }
            ?: return "failed"
        val ttl = data.optLong("ttl")
        val now = System.currentTimeMillis() / 1000
        if (ttl > 0 && event.optLong("issued_at") !in (now - ttl)..(now + 60)) return "failed"
        val manager = app.getSystemService(NotificationManager::class.java)
        val tag = data.optString("tag").takeIf { it.isNotBlank() }
        return try {
            when (message) {
                "clear_notification" -> {
                    val slot = NotificationLedger.tagged(home, tag ?: return "failed")
                    loading.remove(slot)?.cancel()
                    NotificationLedger.remove(app, slot)
                    NotificationLedger.cancel(app, slot)
                    "cleared"
                }
                "remove_channel" -> {
                    val name = data.optString("channel").takeIf { it.isNotBlank() } ?: return "failed"
                    val channel = channelId(home, name)
                    if (channel == "messages") return "blocked"
                    manager.activeNotifications.filter { it.notification.channelId == channel }.forEach {
                        val slot = it.tag ?: return@forEach
                        loading.remove(slot)?.cancel()
                        NotificationLedger.remove(app, slot)
                    }
                    manager.deleteNotificationChannel(channel)
                    "channel_removed"
                }
                "command_stop_tts" -> {
                    // Older integrations may send these literal words with an empty data object.
                    if (event.opt("stop_speech") != true)
                        return post(app, home, manager, event, data, message, tag, receipt, options)
                    if (!options.enabled(home, "speech")) return "blocked"
                    speech?.stop(home)
                    "speech_stopped"
                }
                "TTS" -> {
                    if (!options.enabled(home, "speech")) return "blocked"
                    val player = speech ?: NotificationSpeech(app).also { speech = it }
                    if (player.speak(data)) "speech_requested" else "failed"
                }
                else -> post(app, home, manager, event, data, message, tag, receipt, options)
            }
        } catch (_: SecurityException) {
            "blocked"
        } catch (_: RuntimeException) {
            // A malformed or oversized notification must not disrupt the live socket.
            "failed"
        }
    }

    private fun channelId(home: Configuration, name: String) =
        if (name.isBlank() || name == "General") "messages" else CUSTOM + NotificationLedger.key(home, name)

    private fun channel(context: Context, home: Configuration, manager: NotificationManager,
        data: JSONObject): String? {
        val name = data.optString("channel")
        val id = channelId(home, name)
        val current = manager.getNotificationChannel(id)
        if (current != null) return id.takeUnless { current.importance == NotificationManager.IMPORTANCE_NONE }
        if (id != "messages" && manager.notificationChannels.count { it.id.startsWith(CUSTOM) } >= 48)
            return null
        val importance = when (data.optString("importance")) {
            "high", "max" -> NotificationManager.IMPORTANCE_HIGH
            "low" -> NotificationManager.IMPORTANCE_LOW
            "min" -> NotificationManager.IMPORTANCE_MIN
            else -> NotificationManager.IMPORTANCE_DEFAULT
        }
        val label = if (id == "messages") context.getString(R.string.notifications) else name.take(100)
        val channel = NotificationChannel(id, label, importance)
        // Android owns user choices after the first creation. Keep the Finder,
        // status and tracking channels out of the automation-controlled namespace.
        if (name == "alarm_stream") {
            channel.setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM),
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
        }
        data.optString("vibrationPattern").takeIf { it.isNotBlank() }?.let { pattern ->
            val timings = pattern.split(",").map { it.trim().toLong() }
            require(timings.size in 1..16 && timings.all { it in 0..60000L } && timings.sum() <= 60000)
            channel.vibrationPattern = timings.toLongArray()
            channel.enableVibration(timings.any { it > 0 })
        }
        data.optString("ledColor").takeIf { it.isNotBlank() }?.let {
            channel.lightColor = it.toColorInt()
            channel.enableLights(true)
        }
        manager.createNotificationChannel(channel)
        return id.takeIf { manager.getNotificationChannel(it)?.importance != NotificationManager.IMPORTANCE_NONE }
    }

    private fun post(app: Context, home: Configuration, manager: NotificationManager,
        event: JSONObject, data: JSONObject, message: String, tag: String?, receipt: String,
        options: AlertOptions): String {
        val channel = channel(app, home, manager, data) ?: return "blocked"
        val title = event.optString("title").take(256).ifBlank { app.getString(R.string.app_name) }
        val body = NotificationDisplay.body(message.take(4096), event.opt("formatted") == true)
        val summary = data.optString("subject").take(256).takeIf { it.isNotBlank() } ?: body
        val timeout = data.optLong("timeout").coerceIn(0, 2_419_200)
        val allowActions = options.enabled(home, "actions")
        val path = data.optString("clickAction").ifBlank { data.optString("url") }.ifBlank { data.optString("uri") }
        val target = if (allowActions && path.isNotEmpty())
            NotificationNavigation.pending(app, home, path, "$receipt:body") else null
        val launch = target ?: PendingIntent.getActivity(app, 0, Intent(app, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE)
        val builder = Notification.Builder(app, channel).setSmallIcon(R.drawable.ic_roof)
            .setContentTitle(title).setContentText(summary)
            .setStyle(Notification.BigTextStyle().bigText(body))
            .setContentIntent(launch).setDeleteIntent(NotificationResponse.dismiss(app, receipt, event.opt("formatted") == true))
            .setVisibility(when (data.optString("visibility")) {
                "public" -> Notification.VISIBILITY_PUBLIC
                "secret" -> Notification.VISIBILITY_SECRET
                else -> Notification.VISIBILITY_PRIVATE
            })
            .setOnlyAlertOnce(data.optBoolean("alert_once"))
            .setOngoing(data.optBoolean("persistent") && tag != null)
            .setAutoCancel(!data.optBoolean("sticky"))
            .setTimeoutAfter(timeout * 1000)
        NotificationDisplay.apply(builder, data)
        NotificationDisplay.smallIcon(app, data.optString("notification_icon"))?.let { builder.setSmallIcon(it) }
        data.optString("color").takeIf { it.isNotBlank() }?.let { builder.setColor(it.toColorInt()) }
        data.optString("group").takeIf { it.isNotBlank() }?.let {
            builder.setGroup(NotificationLedger.key(home, it))
        }
        if (allowActions) data.optJSONArray("actions")?.let { buttons ->
            for (i in 0 until minOf(buttons.length(), 3)) {
                val fields = buttons.optJSONObject(i) ?: continue
                NotificationResponse.button(app, home, receipt, i, fields)?.let { builder.addAction(it) }
            }
        }
        val slot = NotificationLedger.record(app, home, receipt, tag, timeout)
        val started = SystemClock.elapsedRealtime()
        loading.remove(slot)?.cancel()
        try {
            val notification = builder.build()
            manager.notify(slot, NotificationLedger.ID, notification)
            NotificationLedger.group(app, slot, notification)
        } catch (error: RuntimeException) {
            NotificationLedger.remove(app, slot)
            throw error
        }

        // Show text immediately. A slow camera must never delay another alert,
        // replay a sound, revive a dismissed alert or overwrite a newer version.
        val image = (data.opt("image") as? String)?.takeIf { it.isNotBlank() }
        val media = image ?: data.opt("icon_url") as? String
        if (!media.isNullOrBlank() && options.enabled(home, "images")) {
            val job = scope.launch {
                try {
                    val bitmap = NotificationMedia.image(app, home, media) ?: return@launch
                    if (!NotificationLedger.current(app, home, receipt) ||
                        !options.enabled(home, "messages") || !options.enabled(home, "images") ||
                        !options.permitted() || SettingsStore(app).read()?.sameDelivery(home) != true ||
                        manager.getNotificationChannel(channel)?.importance == NotificationManager.IMPORTANCE_NONE ||
                        manager.activeNotifications.none { it.tag == slot && it.id == NotificationLedger.ID }) return@launch
                    if (timeout > 0) {
                        val remaining = timeout * 1000 - (SystemClock.elapsedRealtime() - started)
                        if (remaining <= 0) return@launch
                        builder.setTimeoutAfter(remaining)
                    }
                    builder.setOnlyAlertOnce(true)
                    if (image != null) {
                        builder.setStyle(Notification.BigPictureStyle().bigPicture(bitmap).setSummaryText(body))
                    } else {
                        val scale = minOf(1f, 192f / maxOf(bitmap.width, bitmap.height))
                        builder.setLargeIcon(Bitmap.createScaledBitmap(bitmap,
                            (bitmap.width * scale).toInt().coerceAtLeast(1),
                            (bitmap.height * scale).toInt().coerceAtLeast(1), true))
                    }
                    manager.notify(slot, NotificationLedger.ID, builder.build())
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (_: Exception) {
                    // Keep the original text if a picture cannot be shown.
                }
            }
            loading[slot] = job
            job.invokeOnCompletion { if (loading[slot] === job) loading.remove(slot) }
        }
        return "posted"
    }
}
