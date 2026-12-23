package com.smartqasa.view

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.view.View
import android.widget.TextView
import androidx.core.view.isVisible
import com.smartqasa.view.assist.Assist
import com.smartqasa.view.assist.AssistOptions
import com.smartqasa.view.assist.Pipeline
import com.smartqasa.view.connection.ChannelIO
import com.smartqasa.view.connection.DeviceIdentity
import com.smartqasa.view.connection.Session
import com.smartqasa.view.connection.ViewProtocol
import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.core.DisplayMode
import com.smartqasa.view.mobile.PushChannel
import java.security.KeyPairGenerator
import java.security.spec.ECGenParameterSpec
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.json.JSONObject
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37])
class AssistOptionsTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val site = checkNotNull(Dashboard.forSetup("https://example.org/dashboard"))
    private val home = Configuration(site, DisplayMode(Product.kiosk), "sealed", installId = "fixture")
    private val local = AssistOptions(Pipeline.Choice("private-one", "Kitchen"), typeFirst = true,
        speak = false, area = !Product.kiosk)

    @Test fun preferencesFollowTheRegistrationAndNeverFollowAnotherHome() {
        val defaults = AssistOptions(area = Product.kiosk)
        assertEquals(defaults, AssistOptions.read(app, home))
        local.save(app, home)
        assertEquals(local, AssistOptions.read(app, home.copy(credential = "reauthenticated")))
        assertEquals(defaults, AssistOptions.read(app, home.copy(installId = "another")))
        assertEquals(defaults, AssistOptions.read(app,
            home.copy(dashboard = checkNotNull(Dashboard.forSetup("https://other.example.org")))))
        assertEquals(AssistOptions(), AssistOptions.read(app, home.copy(credential = "")))
        val unregistered = home.copy(installId = null)
        local.save(app, unregistered)
        assertEquals(local.copy(area = false), AssistOptions.read(app, unregistered))
        assertEquals(AssistOptions(), AssistOptions.read(app, unregistered.copy(credential = "another")))
        assertFalse(app.getSharedPreferences("view", Context.MODE_PRIVATE)
            .getString("assist_options", null).orEmpty().contains("sealed"))
    }

    @Test fun settingsOfferLocalPipelineSpeechAndAreaChoicesOnAllThreeProducts() {
        shadowOf(app.getSystemService(ConnectivityManager::class.java)).setActiveNetworkInfo(null)
        SettingsStore(app).save(home)
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val host = controller.get()
        if (Product.kiosk) host.unlockSettings() else host.openPhoneDrawer()
        chooseSetting(R.id.openSettings, R.id.assistSettings)
        assertTrue(settingsPage().findViewById<View>(R.id.assistPipeline)!!.isShown)
        assertTrue(settingsPage().findViewById<View>(R.id.assistInput)!!.isShown)
        chooseSetting(R.id.assistSpoken, R.id.assistArea)
        assertEquals(AssistOptions(speak = false, area = !Product.kiosk), AssistOptions.read(app, home))
        assertNull(shadowOf(host).lastRequestedPermission)
        controller.pause().stop().destroy()
    }

    private class Wire(vararg messages: String) : ChannelIO {
        val sent = mutableListOf<JSONObject>()
        private val frames = ArrayDeque(messages.map(::JSONObject))
        override fun send(message: JSONObject) { sent.add(message) }
        override suspend fun read(): JSONObject {
            yield()
            return frames.removeFirst()
        }
        override fun binary(data: ByteArray) = error("No microphone expected")
        override fun close() = Unit
    }

    @Test fun discoveryUsesTheAuthenticatedPipelineListAndSkipsInvalidEntries() = runBlocking {
        val wire = Wire("""{"id":1,"type":"result","success":true,"result":{"pipelines":[
            {"id":"p1","name":" House "},{"id":"p1","name":"Duplicate"},
            {"id":"bad/id","name":"Invalid"},{"id":"p2","name":""},
            {"id":"p3","name":"Office"}]}}""")
        val options = Pipeline.choices(checkNotNull(Pipeline.list(wire)))
        assertEquals("assist_pipeline/pipeline/list", wire.sent.single().getString("type"))
        assertEquals(listOf(Pipeline.Choice("p1","House"), Pipeline.Choice("p3","Office")), options)
        assertNull(Pipeline.list(Wire("""{"id":1,"type":"result","success":false,"result":{}}""")))
    }

    @Test fun deviceContextComesFromTheAuthenticatedOpenAndIsOptional() = runBlocking {
        val key = DeviceIdentity(KeyPairGenerator.getInstance("EC").apply {
            initialize(ECGenParameterSpec("secp256r1"))
        }.generateKeyPair())
        suspend fun device(value: String): String? {
            val wire = Wire(
                """{"id":1,"type":"result","success":true,"result":{"nonce":"${"a".repeat(64)}"}}""",
                """{"id":2,"type":"result","success":true,"result":{"install_id":"${key.id}","device_id":"$value"}}""")
            val protocol = ViewProtocol(wire)
            protocol.open(key, true)
            return PushChannel(protocol).deviceId
        }
        val expected = "b".repeat(32)
        assertEquals(expected, device(expected))
        assertNull(device("invalid"))
        assertEquals(expected, Pipeline.start("lights", null, false, deviceId = expected).getString("device_id"))
        assertFalse(Pipeline.start("lights", null, false).has("device_id"))
    }

    @Test fun keyboardAndFollowUpsRespectOverrideSilenceAndConversationReset() = runBlocking {
        local.save(app, home)
        val controller = Robolectric.buildActivity(MainActivity::class.java)
        val host = controller.get()
        val assist = Assist(host)
        controller.setup()
        val session = Session.guarded(home, site) {}
        assist.show(session)
        val dialog = ShadowDialog.getLatestDialog()
        assertTrue(dialog.findViewById<View>(R.id.question).isVisible)
        assertEquals("Kitchen", dialog.findViewById<TextView>(R.id.assistantName).text.toString())
        val reply = """{"id":2,"type":"event","event":{"type":"intent-end","data":{"intent_output":{
            "conversation_id":"thread","continue_conversation":true,"response":{"speech":{"plain":{"speech":"Which room?"}}}}}}}"""
        val end = """{"id":2,"type":"event","event":{"type":"run-end"}}"""
        val first = Wire(reply, end)
        assist.run(first, "test", site)
        assertEquals("private-one", first.sent.single().getString("pipeline"))
        assertFalse(first.sent.single().has("device_id"))
        val follow = Wire(reply, end)
        assist.run(follow, "Kitchen", site)
        assertEquals("thread", follow.sent.single().getString("conversation_id"))
        val transcript = dialog.findViewById<TextView>(R.id.transcript)
        assertTrue(transcript.text.contains("Which room?"))
        dialog.findViewById<View>(R.id.newConversation).performClick()
        val fresh = Wire(reply, end)
        assist.run(fresh, "test", site)
        assertFalse(fresh.sent.single().has("conversation_id"))
        assist.close()
        assertTrue(transcript.text.isEmpty())
        assist.show(session, "dashboard")
        val muted = Wire(reply, end)
        assertNull(assist.run(muted, null, site))
        assertEquals("dashboard", muted.sent.single().getString("pipeline"))
        assertEquals("intent", muted.sent.single().getString("end_stage"))
        assertEquals(local, AssistOptions.read(app, home))
        assertNull(shadowOf(host).lastRequestedPermission)
        assist.close()
        controller.pause().stop().destroy()
        Unit
    }

    @Test fun anExternalIntentNeverStartsListeningOrSuppliesAPromptDuringSetup() {
        val intent = Intent(Intent.ACTION_ASSIST)
            .putExtra("start_listening", true).putExtra("question", "do something")
        val controller = Robolectric.buildActivity(MainActivity::class.java, intent).setup()
        assertNull(shadowOf(controller.get()).lastRequestedPermission)
        assertTrue(ShadowDialog.getLatestDialog()?.findViewById<View>(R.id.talk) == null)
        controller.pause().stop().destroy()
    }
}
