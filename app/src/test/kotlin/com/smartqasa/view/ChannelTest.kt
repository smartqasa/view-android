package com.smartqasa.view

import android.Manifest
import android.content.pm.PackageManager
import android.view.View
import android.widget.TextView
import com.smartqasa.view.assist.Assist
import com.smartqasa.view.assist.Pipeline
import com.smartqasa.view.connection.ChannelIO
import com.smartqasa.view.connection.HomeRoutes
import com.smartqasa.view.connection.Session
import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.core.DisplayMode
import com.smartqasa.view.mobile.PushChannel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.json.JSONObject
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37])
class ChannelTest {
    private class Fixture(vararg frames: String) : ChannelIO {
        val replies = ArrayDeque(frames.map(::JSONObject))
        val sent = mutableListOf<JSONObject>()
        val audio = mutableListOf<ByteArray>()
        override suspend fun read(): JSONObject {
            yield()
            return replies.removeFirst()
        }
        override fun send(message: JSONObject) { sent.add(message) }
        override fun audio(data: ByteArray) { audio.add(data) }
        override fun close() = Unit
    }

    @Test fun subscriptionIsDeviceSpecificAndWaitsForMatchedPositiveConfirmation() = runBlocking {
        val wire = Fixture(
            """{"id":1,"type":"result","success":true}""",
            """{"id":3,"type":"event","event":{"message":"wrong subscription"}}""",
            """{"id":1,"type":"event","event":{"message":"no receipt"}}""",
            """{"id":1,"type":"event","event":{"message":"denied","hass_confirm_id":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"}}""",
            """{"id":2,"type":"result","success":false}""",
            """{"id":1,"type":"event","event":{"message":"accepted","hass_confirm_id":"bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"}}""",
            """{"id":9,"type":"result","success":true}""",
            """{"id":3,"type":"result","success":true}""",
        )
        val push = PushChannel(wire, "mock_device")
        push.subscribe()
        assertEquals("accepted", push.nextConfirmed().getString("message"))
        assertEquals("mobile_app/push_notification_channel", wire.sent.first().getString("type"))
        assertTrue(wire.sent.first().getBoolean("support_confirm"))
        assertEquals(3, wire.sent.size)
        assertTrue(wire.sent.all { it.getString("webhook_id") == "mock_device" })
        assertEquals("mobile_app/push_notification_confirm", wire.sent.last().getString("type"))
        assertEquals("b".repeat(32), wire.sent.last().getString("confirm_id"))
        val rejected = PushChannel(Fixture("""{"id":1,"type":"result","success":false}"""), "test")
        assertFailsWith<IllegalStateException> { rejected.subscribe() }
        Unit
    }

    private val site = checkNotNull(Dashboard.forSetup("https://test.example.org"))

    private fun openAssist(): Pair<MainActivity, Assist> {
        val controller = Robolectric.buildActivity(MainActivity::class.java)
        val screen = controller.get()
        val assist = Assist(screen)
        controller.setup()
        assist.show(Session(HomeRoutes(screen, screen.lifecycle), Configuration(site, DisplayMode()), site))
        return screen to assist
    }

    @Test fun assistWaitsForTapToTalkBeforeRequestingMicrophoneAccess() {
        val (screen, assist) = openAssist()
        val dialog = ShadowDialog.getLatestDialog()
        assertTrue(dialog.isShowing)
        assertNull(shadowOf(screen).lastRequestedPermission)
        dialog.findViewById<View>(R.id.talk).performClick()
        assertEquals(listOf(Manifest.permission.RECORD_AUDIO),
            shadowOf(screen).lastRequestedPermission.requestedPermissions.toList())
        assist.close()
    }

    @Test fun syntheticSpeechReachesThePreferredPipelineAndNeverRequestsTheMicrophone() = runBlocking {
        val (screen, assist) = openAssist()
        val wire = Fixture(
            """{"id":1,"type":"result","success":true,"result":{"preferred_pipeline":"p","pipelines":[{"id":"p","tts_engine":"test"}]}}""",
            """{"id":2,"type":"result","success":true}""",
            """{"id":2,"type":"event","event":{"type":"run-start","data":{"runner_data":{"stt_binary_handler_id":6}}}}""",
            """{"id":2,"type":"event","event":{"type":"stt-start"}}""",
            """{"id":2,"type":"event","event":{"type":"stt-vad-end"}}""",
            """{"id":2,"type":"event","event":{"type":"stt-end","data":{"stt_output":{"text":"Test question"}}}}""",
            """{"id":2,"type":"event","event":{"type":"intent-end","data":{"intent_output":{"conversation_id":"abc","response":{"speech":{"plain":{"speech":"Test answer"}}}}}}}""",
            """{"id":2,"type":"event","event":{"type":"tts-end","data":{"tts_output":{"url":"/api/tts_proxy/sample.mp3"}}}}""",
            """{"id":2,"type":"event","event":{"type":"run-end"}}""",
        )
        val dialog = ShadowDialog.getLatestDialog()
        val url = assist.run(wire, null, site) { transport, id ->
            assertEquals(screen.getString(R.string.listening), dialog.findViewById<TextView>(R.id.status).text)
            transport.audio(Pipeline.audio(id, byteArrayOf(0, 0, 1, 0)))
        }
        assertContentEquals(byteArrayOf(6, 0, 0, 1, 0), wire.audio.first())
        assertContentEquals(byteArrayOf(6), wire.audio.last())
        assertEquals("https://test.example.org/api/tts_proxy/sample.mp3", url)
        assertTrue(dialog.findViewById<TextView>(R.id.transcript).text.contains("Test answer"))
        assertEquals(PackageManager.PERMISSION_DENIED, screen.checkSelfPermission(Manifest.permission.RECORD_AUDIO))
        val failed = Fixture("""{"id":2,"type":"event","event":{"type":"error"}}""")
        assertFailsWith<IllegalStateException> { assist.run(failed, "test", site) }
        assertEquals("abc", failed.sent.single().getString("conversation_id"))
        assist.close()
    }
}
