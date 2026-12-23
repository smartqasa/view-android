package com.smartqasa.view

import android.Manifest
import android.content.pm.PackageManager
import android.os.Looper
import android.webkit.ValueCallback
import android.webkit.WebView
import com.smartqasa.view.assist.AssistOptions
import com.smartqasa.view.assist.Pipeline
import com.smartqasa.view.assist.PortalAudio
import com.smartqasa.view.assist.PortalSpeech
import com.smartqasa.view.assist.PortalVoice
import com.smartqasa.view.connection.Session
import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.core.DisplayMode
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import org.json.JSONObject
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37])
class PortalVoiceTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val site = checkNotNull(Dashboard.forSetup("https://example.org/smartqasa-dash"))
    private val home = Configuration(site, DisplayMode(Product.kiosk), "fixture", installId = "registered")
    private val token = "aa00".repeat(8)
    private fun advance(ms: Long = 1) = shadowOf(Looper.getMainLooper()).idleFor(ms, TimeUnit.MILLISECONDS)

    private inner class Fixture : PortalAudio {
        val controller = Robolectric.buildActivity(MainActivity::class.java)
        val host = controller.get()
        var deviceId: String? = "1".repeat(32)
        val voice = PortalVoice(host, this) { deviceId }
        val session = Session.guarded(home, site) { throw AssertionError("No network allowed") }
        val events = mutableListOf<JSONObject>()
        val states get() = events.map { it.getString("state") }
        val replies = mutableListOf<Boolean>()
        val spoken = mutableListOf<String>()
        val levels = mutableListOf<Int>()
        val finish = CompletableDeferred<Unit>()
        var closed = false
        var current = true
        var proof = true
        var captures = 0
        var address = site.url
        var pending: ValueCallback<String>? = null
        var wait = false
        val page = object : WebView(app) {
            override fun getUrl() = address
            override fun evaluateJavascript(script: String, callback: ValueCallback<String>?) {
                assertTrue("__viewPortalVoiceCheck" in script)
                if (wait) pending = callback else callback?.onReceiveValue(proof.toString())
            }
        }
        fun send(action: String, id: String = token, text: String? = null, volume: Int? = null) {
            voice.request(PortalSpeech.Command(id, action, text, volume), page, session,
                { current }, { replies += it }, { events += it })
            advance()
        }
        override suspend fun listen(session: Session, pipeline: String?, verify: suspend () -> Unit,
            listening: ((() -> Unit)?) -> Unit): PortalSpeech.Transcript {
            verify()
            assertEquals("chosen", pipeline)
            captures++
            listening { finish.complete(Unit) }
            finish.await()
            listening(null)
            return PortalSpeech.Transcript("Test", "chosen")
        }
        override suspend fun speak(session: Session, pipeline: String?, text: String, verify: suspend () -> Unit) {
            verify()
            assertEquals("chosen", pipeline)
            spoken += text
            awaitCancellation()
        }
        override fun volume(percent: Int) = levels.add(percent)
        override fun stop() { closed = true }
    }

    private fun fixture(mic: Boolean = true, speak: Boolean = true, area: Boolean = false, test: Fixture.() -> Unit) {
        val fixture = Fixture()
        with(fixture) {
            controller.setup()
            AssistOptions(Pipeline.Choice("chosen", "Kitchen"), speak = speak, area = area).save(app, home)
            if (mic) shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
            else shadowOf(app).denyPermissions(Manifest.permission.RECORD_AUDIO)
            try {
                test()
            } finally {
                voice.close()
                controller.pause().stop().destroy()
            }
        }
    }

    @Test fun proofBeforePermissionAndAndroidPromptCannotStartAfterCancel() = fixture(mic = false) {
        proof = false
        send("start")
        assertEquals(listOf(false), replies)
        assertNull(shadowOf(host).lastRequestedPermission)
        proof = true
        send("start")
        assertTrue(replies.last())
        assertEquals(listOf(Manifest.permission.RECORD_AUDIO),
            shadowOf(host).lastRequestedPermission.requestedPermissions.toList())
        voice.pause()
        assertTrue(events.isEmpty())
        send("cancel")
        assertEquals(listOf("ended"), states)
        assertEquals(0, captures)
    }

    @Test fun firstAndroidGrantWaitsForFocusAndDoesNotNeedAnotherTap() = fixture(mic = false) {
        send("start")
        val prompt = checkNotNull(shadowOf(host).lastRequestedPermission)
        current = false
        voice.pause()
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        host.onRequestPermissionsResult(prompt.requestCode, prompt.requestedPermissions,
            intArrayOf(PackageManager.PERMISSION_GRANTED))
        advance(150)
        assertEquals(0, captures)
        current = true
        advance(150)
        assertEquals(1, captures)
        assertEquals(listOf("listening"), states)
        send("cancel")
        assertTrue(closed)
    }

    @Test fun androidDenialReturnsAnErrorWithoutStartingAudio() = fixture(mic = false) {
        send("start")
        val prompt = checkNotNull(shadowOf(host).lastRequestedPermission)
        host.onRequestPermissionsResult(prompt.requestCode, prompt.requestedPermissions,
            intArrayOf(PackageManager.PERMISSION_DENIED))
        advance()
        assertEquals(0, captures)
        assertEquals(listOf("error"), states)
    }

    @Test fun lateProofDuringRouteChangeNeverStartsListening() = fixture {
        address = "https://different.example.org/smartqasa-dash"
        send("start")
        assertEquals(listOf(false), replies)
        address = site.url
        wait = true
        send("start")
        val check = checkNotNull(pending)
        voice.routeChanged(site.origin + "/profile")
        check.onReceiveValue("true")
        advance()
        assertEquals(listOf(false, false), replies)
        assertEquals(0, captures)
    }

    @Test fun onlySameTurnCanStopAndSpeakExactlyOnceAfterTranscript() = fixture {
        send("start")
        assertEquals(listOf("listening"), states)
        assertFalse(events.first().has("deviceId"))
        send("start")
        send("stop", "a".repeat(32))
        send("speak", text = "early")
        send("cancel", "a".repeat(32))
        assertEquals(listOf(true, false, false, false, false), replies)
        send("stop")
        assertTrue(replies.last())
        assertEquals(listOf("listening", "processing", "transcript"), states)
        val transcript = events.last()
        assertEquals("Test", transcript.getString("text"))
        assertEquals("chosen", transcript.getString("pipeline"))
        assertTrue(transcript.getBoolean("speak"))
        assertFalse(transcript.has("deviceId"))
        assertTrue(events.all { it.getString("id") == token })
        send("speak", text = "Hello")
        assertTrue(replies.last())
        send("speak", text = "repeat")
        assertFalse(replies.last())
        assertEquals(listOf("Hello"), spoken)
        assertEquals(listOf(100), levels)
        voice.pause()
        assertTrue(closed)
        assertEquals("ended", states.last())
        assertEquals(1, captures)
    }

    @Test fun volumeOnlyTouchesTheMatchingVisibleReplyAfterSpeak() = fixture {
        send("start")
        send("volume", volume = 5)
        assertFalse(replies.last())
        send("stop")
        send("volume", volume = 10)
        assertFalse(replies.last())
        assertTrue(levels.isEmpty())
        send("speak", text = "Hello", volume = 0)
        assertTrue(replies.last())
        send("volume", id = "b".repeat(32), volume = 20)
        assertFalse(replies.last())
        send("speak", text = "repeat", volume = 90)
        assertFalse(replies.last())
        send("volume", volume = 45)
        assertTrue(replies.last())
        current = false
        send("volume", volume = 70)
        assertFalse(replies.last())
        current = true
        send("cancel")
        send("volume", volume = 100)
        assertFalse(replies.last())
        assertEquals(listOf(0, 45), levels)
        assertEquals(listOf("Hello"), spoken)
    }

    @Test fun deviceAreaUsesFreshSubscriptionForListeningAndTranscript() = fixture(area = true) {
        send("start")
        assertEquals(deviceId, events.first().getString("deviceId"))
        deviceId = null
        send("stop")
        assertFalse(events.last().has("deviceId"))
    }

    @Test fun revokedDocumentStopsLiveRecordingWithoutTranscript() = fixture {
        send("start")
        current = false
        advance(550)
        assertTrue(closed)
        finish.complete(Unit)
        advance()
        assertEquals(listOf("listening", "error"), states)
        send("speak", text = "never")
        assertFalse(replies.last())
    }

    @Test fun mutedUserReceivesTranscriptAndNeverPlaysAudio() = fixture(speak = false) {
        send("start")
        send("stop")
        assertEquals(listOf("listening", "processing", "transcript", "ended"), states)
        assertFalse(events[2].getBoolean("speak"))
        send("speak", text = "never")
        assertTrue(spoken.isEmpty())
        assertTrue(levels.isEmpty())
        assertFalse(replies.last())
    }
}
