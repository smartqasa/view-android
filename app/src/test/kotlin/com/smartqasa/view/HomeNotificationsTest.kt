package com.smartqasa.view

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.graphics.Color
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.core.DisplayMode
import com.smartqasa.view.mobile.AlertOptions
import com.smartqasa.view.mobile.HomeNotifications
import com.smartqasa.view.mobile.NotificationLedger
import com.smartqasa.view.mobile.NotificationDisplay
import org.json.JSONArray
import org.json.JSONObject
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import kotlin.test.*

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37])
class HomeNotificationsTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val manager get() = app.getSystemService(NotificationManager::class.java)
    private val options get() = AlertOptions(app)
    private val home = Configuration(checkNotNull(Dashboard.forSetup("https://home.example.org")),
        DisplayMode(kiosk = Product.kiosk), "test-session", installId = "installation")
    private val first = "a".repeat(32)
    private val second = "b".repeat(32)
    private val notices get() = shadowOf(manager).allNotifications.filter { it.channelId != "connection" }

    @BeforeTest fun enable() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        options.set(home, "messages", true)
    }

    @AfterTest fun clear() = HomeNotifications.clear(app)

    private fun event(message: String, data: JSONObject, receipt: String = first) =
        JSONObject().put("kind", "notification").put("hass_confirm_id", receipt)
            .put("message", message).put("title", "Garage").put("data", data)

    private fun send(message: String, data: JSONObject, receipt: String = first) =
        HomeNotifications.receive(app, home, event(message, data, receipt))

    @Test fun countdownAndElapsedTimersUseSecondsAndPreserveOrdinaryTimestamps() {
        fun timer(seconds: Long, relative: Boolean, enabled: Boolean): Notification {
            val builder = Notification.Builder(app, "messages")
            NotificationDisplay.apply(builder, JSONObject().put("when", seconds)
                .put("when_relative", relative).put("chronometer", enabled), 100_000L)
            return builder.build()
        }
        val countdown = timer(30, true, true)
        assertEquals(130_000L, countdown.`when`)
        assertTrue(countdown.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER))
        assertTrue(countdown.extras.getBoolean(Notification.EXTRA_CHRONOMETER_COUNT_DOWN))
        val elapsed = timer(-20, true, true)
        assertEquals(80_000L, elapsed.`when`)
        assertFalse(elapsed.extras.getBoolean(Notification.EXTRA_CHRONOMETER_COUNT_DOWN))
        val timestamp = timer(1_800_000_000L, false, false)
        assertEquals(1_800_000_000_000L, timestamp.`when`)
        assertFalse(timestamp.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER))
    }

    @Test fun progressUpdatesOneNotificationAndMinusOneRemovesTheBar() {
        val fields = JSONObject().put("tag", "laundry").put("progress_max", 100).put("progress", 30)
        assertEquals("posted", send("Washing", fields))
        assertEquals(30, notices.single().extras.getInt(Notification.EXTRA_PROGRESS))
        assertEquals(100, notices.single().extras.getInt(Notification.EXTRA_PROGRESS_MAX))
        assertEquals("posted", send("Finishing", fields.put("progress_indeterminate", true), second))
        assertTrue(notices.single().extras.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE))
        assertEquals("posted", send("Finished", fields.put("progress", -1), "c".repeat(32)))
        val done = notices.single().extras
        assertEquals(0, done.getInt(Notification.EXTRA_PROGRESS_MAX))
        assertFalse(done.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE))
        assertEquals("failed", send("Malformed", fields.put("progress", 101)))
    }

    @Test fun onlyRichMessagesStyleTextAndNeverCreateInteractiveLinks() {
        val text = """<b><span style="color: red">Open</span></b><br><i>Garage</i>"""
        val fields = JSONObject().put("tag", "format")
        val plain = event(text, fields)
        assertEquals("posted", HomeNotifications.receive(app, home, plain))
        assertEquals(text, notices.single().extras.getString(Notification.EXTRA_TEXT))
        val rich = event(text, fields, second).put("formatted", true)
        assertEquals("posted", HomeNotifications.receive(app, home, rich))
        val body = assertIs<Spanned>(notices.single().extras.getCharSequence(Notification.EXTRA_BIG_TEXT))
        assertEquals("Open\nGarage", body.toString())
        assertEquals(2, body.getSpans(0, body.length, StyleSpan::class.java).size)
        assertEquals(1, body.getSpans(0, body.length, ForegroundColorSpan::class.java).size)
        val link = """<b>See</b> <a href="example:">here</a>"""
        assertEquals(link, NotificationDisplay.body(link, true))
    }

    @Test fun customStatusIconsAreLocalAndUnknownNamesFallBackToView() {
        assertNotNull(NotificationDisplay.smallIcon(app, "mdi:cellphone"))
        assertNotNull(NotificationDisplay.smallIcon(app, "mdi:garage-open"))
        assertNull(NotificationDisplay.smallIcon(app, "mdi:not-an-icon-in-view"))
        assertNull(NotificationDisplay.smallIcon(app, "https://example.org"))
        assertEquals("posted", send("Alarm", JSONObject().put("notification_icon", "mdi:missing-icon")))
        assertEquals(R.drawable.ic_roof, notices.single().smallIcon.resId)
    }

    @Test fun onlyAnExplicitApprovedStopCanSilenceAnnouncements() {
        val stop = event("command_stop_tts", JSONObject())
        assertEquals("posted", HomeNotifications.receive(app, home, stop))
        assertEquals("command_stop_tts", notices.single().extras.getString(Notification.EXTRA_TEXT))
        stop.put("stop_speech", true)
        assertEquals("blocked", HomeNotifications.receive(app, home, stop))
        options.set(home, "speech", true)
        assertEquals("speech_stopped", HomeNotifications.receive(app, home, stop))
        assertEquals(1, notices.size)
        options.set(home, "speech", false)
    }

    @Test fun replacementAndClearAreScopedToTheTagAndRegistration() {
        val fields = JSONObject().put("tag", "garage").put("persistent", true)
            .put("sticky", true).put("alert_once", true).put("group", "doors")
            .put("color", "#ff0000").put("subject", "Check door").put("timeout", 60)
        assertEquals("posted", send("Open", fields))
        val original = notices.single()
        assertEquals("Check door", original.extras.getString(Notification.EXTRA_TEXT))
        assertEquals("Open", original.extras.getString(Notification.EXTRA_BIG_TEXT))
        assertEquals(Notification.VISIBILITY_PRIVATE, original.visibility)
        assertTrue(original.flags and Notification.FLAG_ONGOING_EVENT != 0)
        assertTrue(original.flags and Notification.FLAG_ONLY_ALERT_ONCE != 0)
        assertTrue(original.flags and Notification.FLAG_AUTO_CANCEL == 0)
        assertNotNull(original.group)
        assertEquals(60_000, original.timeoutAfter)
        assertEquals(Color.RED, original.color)
        assertFalse(NotificationLedger.current(app, home.copy(installId = "other"), first))
        assertEquals("posted", send("Still open", fields, second))
        assertEquals("Still open", notices.single().extras.getString(Notification.EXTRA_BIG_TEXT))
        assertFalse(NotificationLedger.current(app, home, first))
        assertTrue(NotificationLedger.current(app, home, second))
        assertEquals("failed", send("clear_notification", JSONObject()))
        assertEquals("posted", send("Unrelated", JSONObject(), "c".repeat(32)))
        assertEquals("cleared", send("clear_notification", JSONObject().put("tag", "garage")))
        assertFalse(NotificationLedger.current(app, home, second))
        assertEquals("Unrelated", notices.single().extras.getString(Notification.EXTRA_TEXT))
    }

    @Test fun channelChoicePersistsAndCannotHijackTheFinder() {
        val data = JSONObject().put("channel", "alarm_stream").put("importance", "high")
            .put("ledColor", "#00ff00").put("vibrationPattern", "0,100,50,100")
        assertEquals("posted", send("Open", data))
        val id = notices.single().channelId
        assertNotEquals("alarm_stream", id)
        val channel = manager.getNotificationChannel(id)
        assertEquals(NotificationManager.IMPORTANCE_HIGH, channel.importance)
        assertContentEquals(longArrayOf(0, 100, 50, 100), channel.vibrationPattern)
        assertEquals(Color.GREEN, channel.lightColor)
        assertEquals("posted", send("Second", data.put("importance", "min"), second))
        assertEquals(NotificationManager.IMPORTANCE_HIGH, manager.getNotificationChannel(id).importance)
        assertEquals("channel_removed", send("remove_channel", JSONObject().put("channel", "alarm_stream")))
        assertNull(manager.getNotificationChannel(id))
        assertEquals("blocked", send("remove_channel", JSONObject().put("channel", "General")))
    }

    @Test fun actionButtonsAndRepliesAreExplicitAndWithdrawable() {
        fun action(name: String) = JSONObject().put("action", name).put("title", "Select")
        val fields = JSONObject().put("actions", JSONArray()
            .put(action("CLOSE").put("authenticationRequired", true))
            .put(action("REPLY").put("textInputPlaceholder", "Type a message"))
            .put(action("SNOOZE")).put(action("EXTRA")))
        assertEquals("posted", send("Open", fields))
        val buttons = notices.single().actions
        assertEquals(3, buttons.size)
        assertTrue(buttons[0].isAuthenticationRequired)
        assertTrue(buttons[0].actionIntent.isImmutable)
        assertFalse(buttons[1].actionIntent.isImmutable)
        assertNotEquals(buttons[0].actionIntent, buttons[2].actionIntent)
        assertEquals("reply_text", buttons[1].remoteInputs.single().resultKey)
        assertEquals("Type a message", buttons[1].remoteInputs.single().label)
        val intent = shadowOf(buttons[0].actionIntent).savedIntent
        assertEquals(app.packageName, intent.component?.packageName)
        assertEquals("CLOSE", intent.getStringExtra("name"))
        assertEquals(first, intent.getStringExtra("receipt"))
        options.set(home, "actions", false)
        assertFalse(NotificationLedger.current(app, home, first))
        assertEquals("posted", send("Open", fields, second))
        assertTrue(notices.last().actions.isNullOrEmpty())
    }

    @Test fun anAlertCannotGrantPermissionsOrRunAnAdministrativeCommand() {
        val data = JSONObject().put("tts_text", "Check the garage")
        assertFalse(options.enabled(home, "speech"))
        assertEquals("blocked", send("TTS", data))
        assertEquals("failed", HomeNotifications.receive(app, home, event("TTS", data).put("kind", "command")))
        assertEquals("failed", HomeNotifications.receive(app, home,
            event("Old", data.put("ttl", 30)).put("issued_at", 1)))
        assertEquals("posted", send("view_find_phone", JSONObject()))
        assertEquals("messages", notices.single().channelId)
        options.set(home, "speech", true)
        options.set(home, "messages", false)
        assertFalse(options.enabled(home, "speech"))
        assertFalse(NotificationLedger.current(app, home, first))
        assertEquals("blocked", send("Open", JSONObject()))
        assertEquals("blocked", HomeNotifications.receive(app, home.copy(installId = "other"), event("Open", JSONObject())))
    }
}
