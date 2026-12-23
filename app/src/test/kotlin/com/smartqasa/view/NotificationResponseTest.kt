package com.smartqasa.view

import android.Manifest
import android.app.NotificationManager
import android.os.Looper
import android.speech.tts.TextToSpeech
import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.core.DisplayMode
import com.smartqasa.view.mobile.AlertOptions
import com.smartqasa.view.mobile.DiagnosticHistory
import com.smartqasa.view.mobile.HomeNotifications
import com.smartqasa.view.mobile.NotificationLedger
import com.smartqasa.view.mobile.NotificationResponse
import com.smartqasa.view.mobile.NotificationSpeech
import org.json.JSONObject
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowTextToSpeech
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37])
class NotificationResponseTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val manager get() = app.getSystemService(NotificationManager::class.java)
    private val home = Configuration(checkNotNull(Dashboard.forSetup("https://ha.example.org")),
        DisplayMode(kiosk = Product.kiosk), "fixture", installId = "current")
    private val other = home.copy(installId = "another")
    private val first = "a".repeat(32)
    private val second = "b".repeat(32)

    @BeforeTest fun enable() {
        SettingsStore(app).save(home)
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        shadowOf(manager).setNotificationsEnabled(true)
        AlertOptions(app).set(home, "messages", true)
    }

    @AfterTest fun clear() = HomeNotifications.clear(app)

    private fun send(message: String, data: JSONObject = JSONObject(), receipt: String = first,
        formatted: Boolean = false, stopSpeech: Boolean = false) =
        HomeNotifications.receive(app, home, JSONObject().put("kind", "notification")
            .put("hass_confirm_id", receipt).put("message", message).put("data", data).apply {
                if (formatted) put("formatted", true)
                if (stopSpeech) put("stop_speech", true)
            })

    @Test fun onlyAnExplicitDeleteIntentConsumesTheCurrentReceiptOnce() {
        val fields = JSONObject().put("tag", "door")
        assertEquals("posted", send("Open", fields))
        val notice = shadowOf(manager).allNotifications.single()
        assertTrue(notice.deleteIntent.isImmutable)
        assertFalse(shadowOf(notice.deleteIntent).savedIntent.getBooleanExtra("report", false))
        val receiver = NotificationResponse()
        receiver.onReceive(app, shadowOf(notice.contentIntent).savedIntent)
        assertTrue(NotificationLedger.current(app, home, first))
        assertEquals("posted", send("Still open", fields, second, formatted = true))
        receiver.onReceive(app, shadowOf(notice.deleteIntent).savedIntent)
        assertTrue(NotificationLedger.current(app, home, second))
        assertFalse(NotificationLedger.consumeDismissal(app, other, second))
        val replacement = shadowOf(manager).allNotifications.single()
        assertTrue(shadowOf(replacement.deleteIntent).savedIntent.getBooleanExtra("report", false))
        receiver.onReceive(app, shadowOf(replacement.deleteIntent).savedIntent)
        assertFalse(NotificationLedger.current(app, home, second))
        assertFalse(NotificationLedger.consumeDismissal(app, home, second))
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(3))
    }

    @Test fun remoteClearAndRegistrationCleanupNeverLeaveADismissibleReceipt() {
        val fields = JSONObject().put("tag", "door")
        assertEquals("posted", send("Open", fields))
        assertEquals("cleared", send("clear_notification", fields, second))
        assertFalse(NotificationLedger.consumeDismissal(app, home, first))
        assertEquals("posted", send("New", fields, second))
        AlertOptions(app).set(home, "messages", false)
        assertFalse(NotificationLedger.consumeDismissal(app, home, second))
    }

    @Test fun stoppingDuringInitializationDiscardsTheQueueAndIgnoresLateCallbacks() {
        AlertOptions(app).set(home, "speech", true)
        val data = JSONObject().put("tts_text", "First")
        val speech = NotificationSpeech(app)
        assertTrue(speech.speak(data))
        assertTrue(speech.speak(data.put("tts_text", "Queued")))
        val engine = shadowOf(ShadowTextToSpeech.getLastTextToSpeechInstance())
        speech.stop(other)
        assertFalse(engine.isShutdown)
        speech.stop(home)
        assertTrue(engine.isShutdown)
        assertTrue(speech.speak(data.put("tts_text", "Next")))
        val next = shadowOf(ShadowTextToSpeech.getLastTextToSpeechInstance())
        engine.onInitListener.onInit(TextToSpeech.SUCCESS)
        next.onInitListener.onInit(TextToSpeech.SUCCESS)
        shadowOf(Looper.getMainLooper()).idle()
        assertNull(engine.lastSpokenText)
        assertEquals(listOf("Next"), next.spokenTextList.toList())
        speech.close()
    }

    @Test fun stopCommandInterruptsPlaybackWithoutPostingAnAlertOrSpeakingTheQueue() {
        AlertOptions(app).set(home, "speech", true)
        assertEquals("speech_requested", send("TTS", JSONObject().put("tts_text", "First")))
        assertEquals("speech_requested", send("TTS", JSONObject().put("tts_text", "Queued"), second))
        val engine = shadowOf(ShadowTextToSpeech.getLastTextToSpeechInstance())
        val main = shadowOf(Looper.getMainLooper())
        main.idle()
        engine.onInitListener.onInit(TextToSpeech.SUCCESS)
        main.runOneTask()
        assertEquals("First", engine.lastSpokenText)
        assertFalse(engine.isShutdown)
        assertEquals("speech_stopped", send("command_stop_tts", receipt = "c".repeat(32), stopSpeech = true))
        assertTrue(engine.isStopped)
        assertTrue(engine.isShutdown)
        main.idle()
        assertEquals(listOf("First"), engine.spokenTextList.toList())
        assertEquals("speech_stopped", send("command_stop_tts", receipt = "d".repeat(32), stopSpeech = true))
        assertEquals("speech_stopped", DiagnosticHistory.entries(app, home).first().result)
        assertTrue(shadowOf(manager).allNotifications.isEmpty())
    }

    @Test fun literalStopSpeechWithEmptyV1FeedbackDataDoesNotStopSpeech() {
        AlertOptions(app).set(home, "speech", true)
        assertEquals("speech_requested", send("TTS", JSONObject().put("tts_text", "First")))
        val engine = shadowOf(ShadowTextToSpeech.getLastTextToSpeechInstance())
        assertEquals("posted", send("command_stop_tts", receipt = second))
        assertFalse(engine.isShutdown)
        assertEquals("command_stop_tts", shadowOf(manager).allNotifications.single()
            .extras.getString(android.app.Notification.EXTRA_TEXT))
    }
}
