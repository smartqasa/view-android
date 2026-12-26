package com.smartqasa.view

import android.Manifest
import android.content.pm.PackageManager
import android.view.View
import android.widget.TextView
import com.smartqasa.view.assist.Assist
import com.smartqasa.view.assist.Pipeline
import com.smartqasa.view.connection.ChannelIO
import com.smartqasa.view.connection.DeviceIdentity
import com.smartqasa.view.connection.ViewProtocol
import com.smartqasa.view.connection.ViewFailure
import com.smartqasa.view.connection.ViewError
import com.smartqasa.view.connection.HomeRoutes
import com.smartqasa.view.connection.Session
import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.core.DisplayMode
import com.smartqasa.view.mobile.PushChannel
import com.smartqasa.view.mobile.RestartRecovery
import com.smartqasa.view.mobile.DevicePermissions
import com.smartqasa.view.mobile.DeliveryBackoff
import com.smartqasa.view.mobile.CaptureRequest
import com.smartqasa.view.mobile.Destination
import com.smartqasa.view.mobile.Status
import com.smartqasa.view.mobile.destination
import com.smartqasa.view.mobile.retryDelivery
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import kotlinx.coroutines.launch
import kotlinx.coroutines.CoroutineStart
import com.smartqasa.view.mobile.ProtectionCommand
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
        override fun binary(data: ByteArray) { audio.add(data) }
        override fun close() = Unit
    }

    private suspend fun subscribed(wire: Fixture, protection: Boolean = false,
        reportResult: (Boolean) -> Unit = {},
        notifications: Boolean = false,
        dismissals: Boolean = false,
        commands: Boolean = false,
        window: RestartRecovery.Window? = null,
        eligible: () -> Boolean = { false }): PushChannel {
        val pair = java.security.KeyPairGenerator.getInstance("EC").apply {
            initialize(java.security.spec.ECGenParameterSpec("secp256r1"))
        }.generateKeyPair()
        val key = DeviceIdentity(pair)
        wire.replies.addFirst(JSONObject("""{"id":2,"type":"result","success":true,"result":{"install_id":"${key.id}"}}"""))
        wire.replies.addFirst(JSONObject("""{"id":1,"type":"result","success":true,"result":{"nonce":"${"a".repeat(64)}"}}"""))
        if (protection) wire.replies[1].getJSONObject("result").put("features", org.json.JSONArray().put("kiosk_protection"))
        if (notifications) wire.replies.forEach {
            it.getJSONObject("result").put("features", org.json.JSONArray().put("device_permissions").put("notifications_v1"))
        }
        if (dismissals) wire.replies.first().getJSONObject("result").getJSONArray("features").put("notifications_v2")
        if (commands) wire.replies.first().getJSONObject("result").getJSONArray("features").put("notification_commands_v1")
        val protocol = ViewProtocol(wire)
        protocol.open(key, true, notificationCommands = window == null)
        assertTrue(wire.sent[1].getBoolean("subscribe"))
        assertTrue(!wire.sent[1].getBoolean("enroll"))
        assertEquals(notifications && dismissals && commands && window == null, protocol.supportsNotificationCommands)
        return PushChannel(protocol, eligible, reportResult = reportResult,
            acceptEvent = { window?.accepts(it) != false })
    }

    @Test fun missingPageRequiresFreshAcknowledgmentAndOnlyPermitsRestart() = runBlocking {
        var now = 100L
        val window = RestartRecovery.Window { now }
        val wire = Fixture()
        val push = subscribed(wire, notifications = true, dismissals = true, commands = true, window = window)
        assertTrue(!wire.sent[1].has("notification_commands_v1"))
        fun command(id: String, action: String) = JSONObject("""{"id":2,"type":"event","event":{
            "kind":"command","message":"view_maintenance","hass_confirm_id":"${id.repeat(32)}",
            "data":{"command":"$action"}}}""")
        val report = launch(start = CoroutineStart.UNDISPATCHED) {
            window.report(push) { DevicePermissions(reboot = true) }
        }
        try {
            val fields = wire.sent[2]
            assertTrue(!fields.getJSONObject("permissions").getBoolean("reboot"))
            val status = fields.getJSONObject("status")
            assertEquals(setOf("last_check_in", "display_mode", "view_remote_maintenance"),
                status.keys().asSequence().toSet())
            assertEquals("Kiosk", status.getString("display_mode"))
            assertTrue(status.getBoolean("view_remote_maintenance"))
            wire.replies.add(command("1", "restart"))
            wire.replies.add(JSONObject("""{"type":"result","id":3,"success":true,"result":{}}"""))
            for ((index, action) in listOf("clear_cache", "reboot", "update_view", "screen_off",
                "volume", "restart").withIndex()) wire.replies.add(command((index + 2).toString(), action))
            wire.replies.add(JSONObject("""{"type":"result","id":4,"success":true}"""))
            val event = push.nextConfirmed()
            assertEquals("7".repeat(32), event.getString("hass_confirm_id"))
            assertEquals(4, wire.sent.size)
            assertTrue(window.accepts(event))
            assertTrue(!window.accepts(JSONObject().put("kind", "notification").put("device_command", true)))
            assertTrue(!RestartRecovery.Window { now }.accepts(event))
            now += 240_000
            assertTrue(!window.accepts(event))
        } finally { report.cancel() }
    }

    @Test fun earlyHomeAssistantRestartRetriesTheSameRegistrationWithoutEnrolling() = runBlocking {
        val key = DeviceIdentity(java.security.KeyPairGenerator.getInstance("EC").apply {
            initialize(java.security.spec.ECGenParameterSpec("secp256r1"))
        }.generateKeyPair())
        val saved = Configuration(checkNotNull(Dashboard.forSetup("https://ha.example.org")),
            DisplayMode(Product.kiosk), "session", installId = key.id)
        val backoff = DeliveryBackoff()
        for (limit in listOf(2_000L, 4_000L, 8_000L, 16_000L, 32_000L, 60_000L, 60_000L)) {
            val early = Fixture("""{"id":1,"type":"result","success":false,"error":{"code":"unknown_command"}}""")
            val failure = assertFailsWith<ViewFailure> { ViewProtocol(early).open(key, true) }
            assertEquals(ViewError.MISSING, failure.reason)
            assertTrue(saved.retryDelivery(failure.reason))
            assertTrue(backoff.next() in (limit * 3 / 4)..limit)
            assertEquals("smartqasa_view/v1/challenge", early.sent.single().getString("type"))
        }
        val ready = Fixture(
            """{"id":1,"type":"result","success":true,"result":{"nonce":"${"a".repeat(64)}"}}""",
            """{"id":2,"type":"result","success":true,"result":{"install_id":"${key.id}"}}""")
        ViewProtocol(ready).open(key, true)
        assertTrue(ready.sent.last().getBoolean("subscribe"))
        assertTrue(!ready.sent.last().getBoolean("enroll"))
    }

    @Test fun startupRetryCannotReviveUnregisteredOrRejectedSubscriptions() {
        val saved = Configuration(checkNotNull(Dashboard.forSetup("https://ha.example.org")),
            DisplayMode(Product.kiosk), "session", installId = "registered")
        assertEquals(setOf(ViewError.MISSING, ViewError.INVALID, ViewError.UNAVAILABLE),
            ViewError.entries.filter(saved::retryDelivery).toSet())
        assertTrue(!saved.copy(installId = null).retryDelivery(ViewError.MISSING))
        assertTrue(!saved.copy(credential = null).retryDelivery(ViewError.MISSING))
    }

    @Test fun commandsAreNegotiatedSeparatelyFromTheExistingNotificationVersions() = runBlocking {
        for (dismissals in listOf(false, true)) {
            val wire = Fixture()
            subscribed(wire, notifications = true, dismissals = dismissals, commands = true)
            assertEquals(dismissals, wire.sent[1].optBoolean("notification_commands_v1"))
        }
    }

    @Test fun dismissalsRequireV2AndSendOnlyReceiptsEvenForClearAll() = runBlocking {
        val legacy = Fixture()
        subscribed(legacy, notifications = true).notificationCleared("a".repeat(32))
        assertTrue(!legacy.sent[1].has("notifications_v2"))
        assertEquals(2, legacy.sent.size)

        val wire = Fixture()
        val push = subscribed(wire, notifications = true, dismissals = true)
        assertTrue(wire.sent[1].getBoolean("notifications_v1"))
        assertTrue(wire.sent[1].getBoolean("notifications_v2"))
        repeat(12) { index ->
            val receipt = index.toString(16).repeat(32)
            push.notificationCleared(receipt)
            val packet = wire.sent[index + 2]
            assertEquals("smartqasa_view/v1/notification_cleared", packet.getString("type"))
            assertEquals(index + 3, packet.getInt("id"))
            assertEquals(receipt, packet.getString("confirm_id"))
            assertEquals(3, packet.length())
        }
    }

    @Test fun aButtonReplySharesTheAuthenticatedSubscriptionWithoutConsumingAnUnrelatedAlert() = runBlocking {
        val wire = Fixture()
        val push = subscribed(wire, notifications = true)
        assertTrue(wire.sent[1].getBoolean("notifications_v1"))
        val first = "a".repeat(32)
        val second = "b".repeat(32)
        push.notificationStatus(first, "posted")
        val reply = launch(start = CoroutineStart.UNDISPATCHED) {
            assertTrue(push.notificationAction(first, "REPLY", "Yes"))
        }
        assertEquals("smartqasa_view/v1/notification_status", wire.sent[2].getString("type"))
        assertEquals("posted", wire.sent[2].getString("status"))
        assertEquals("smartqasa_view/v1/notification_action", wire.sent[3].getString("type"))
        assertEquals(first, wire.sent[3].getString("confirm_id"))
        assertEquals("Yes", wire.sent[3].getString("reply_text"))
        wire.replies.add(JSONObject("""{"type":"result","id":3,"success":true}"""))
        wire.replies.add(JSONObject("""{"type":"event","id":2,"event":{"kind":"notification","message":"next","hass_confirm_id":"$second"}}"""))
        wire.replies.add(JSONObject("""{"type":"result","id":4,"success":true}"""))
        wire.replies.add(JSONObject("""{"type":"result","id":5,"success":true}"""))
        assertEquals(second, push.nextConfirmed().getString("hass_confirm_id"))
        reply.join()
        val old = subscribed(Fixture())
        assertTrue(!old.notificationAction(second, "CLOSE", null))
        val lost = launch(start = CoroutineStart.UNDISPATCHED) {
            assertTrue(!push.notificationAction(second, "CLOSE", null))
        }
        push.disconnected()
        lost.join()
    }

    @Test fun rejectedReadingsWithdrawOnceAndRecoverWithoutDroppingTheNotificationSocket() = runBlocking {
        val wire = Fixture()
        val results = mutableListOf<Boolean>()
        val push = subscribed(wire, reportResult = { results += it })
        val status = JSONObject().put("status", Status(80, true, true, false).fields())
        val retry = DeliveryBackoff(10_000L)
        for (i in 0..5) {
            val id = wire.sent.size + 1
            val corrected = i == 5
            val response = JSONObject().put("type", "result").put("id", id).put("success", corrected)
            if (!corrected) response.put("error", JSONObject().put("code", "invalid_report")
                .put("message", "private server text"))
            wire.replies.add(response)
            if (i == 0) wire.replies.add(JSONObject("""{"type":"result","id":4,"success":true}"""))
            val receipt = i.toString().repeat(32)
            wire.replies.add(JSONObject("""{"id":2,"type":"event","event":{"kind":"notification","message":"ok","hass_confirm_id":"$receipt"}}"""))
            wire.replies.add(JSONObject().put("type", "result").put("id", id + if (i == 0) 2 else 1).put("success", true))
            val task = launch(start = CoroutineStart.UNDISPATCHED) {
                assertEquals(corrected, push.report(JSONObject(status.toString())))
            }
            assertEquals("ok", push.nextConfirmed().getString("message"))
            task.join()
            assertEquals(corrected, results.last())
            val limit = (10_000L shl i).coerceAtMost(60_000L)
            assertTrue(retry.next() in limit * 3 / 4..limit)
        }
        retry.reset()
        assertTrue(retry.next() in 7_500L..10_000L)
        assertEquals(1, wire.sent.count { it.has("status") && it.isNull("status") })
        assertEquals(1, wire.sent.count { it.optBoolean("subscribe") })
        assertTrue(wire.sent.none { "private server text" in it.toString() })
    }

    @Test fun unavailableReportRequiresReconnectionWithoutInvalidSampleWithdrawal() = runBlocking {
        val wire = Fixture("""{"id":3,"type":"result","success":false,"error":{"code":"unavailable"}}""",
            """{"id":2,"type":"event","event":{"kind":"unavailable"}}""")
        val push = subscribed(wire)
        val task = launch(start = CoroutineStart.UNDISPATCHED) {
            assertEquals(ViewError.UNAVAILABLE, assertFailsWith<ViewFailure> {
                push.report(JSONObject().put("status", Status(80, true, true, false).fields()))
            }.reason)
        }
        assertEquals(ViewError.UNAVAILABLE, assertFailsWith<ViewFailure> { push.nextConfirmed() }.reason)
        task.join()
        assertEquals(3, wire.sent.size)
    }

    @Test fun subscriptionIsDeviceSpecificAndWaitsForMatchedPositiveConfirmation() = runBlocking {
        val wire = Fixture(
            """{"id":3,"type":"event","event":{"kind":"revoked"}}""",
            """{"id":2,"type":"event","event":{"kind":"command","message":"no receipt"}}""",
            """{"id":2,"type":"event","event":{"kind":"notification","message":"denied","hass_confirm_id":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"}}""",
            """{"id":3,"type":"result","success":false}""",
            """{"id":2,"type":"event","event":{"kind":"command","message":"replay","hass_confirm_id":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"}}""",
            """{"id":2,"type":"event","event":{"kind":"notification","message":"accepted","hass_confirm_id":"bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"}}""",
            """{"id":9,"type":"result","success":true}""",
            """{"id":4,"type":"result","success":true}""",
        )
        val push = subscribed(wire)
        assertEquals("accepted", push.nextConfirmed().getString("message"))
        assertEquals(4, wire.sent.size)
        assertTrue(wire.sent.all { !it.has("webhook_id") })
        assertEquals("smartqasa_view/v1/confirm", wire.sent.last().getString("type"))
        assertEquals("b".repeat(32), wire.sent.last().getString("confirm_id"))
    }

    @Test fun terminalEventsInterruptPendingCommandsWithoutAReceipt() = runBlocking {
        for (error in listOf(ViewError.REPLACED, ViewError.UNAVAILABLE, ViewError.REVOKED)) {
            val push = subscribed(Fixture(
                """{"type":"event","id":2,"event":${capture()}}""",
                """{"type":"event","id":2,"event":{"kind":"${error.name.lowercase()}"}}""",
                """{"type":"result","id":3,"success":true}"""))
            assertEquals(error, assertFailsWith<ViewFailure> { push.nextConfirmed() }.reason)
        }
    }

    private val site = checkNotNull(Dashboard.forSetup("https://test.example.org"))
    private val rid = "1234567890abcdef".repeat(2)
    private val receipt = "b".repeat(32)
    private val issued = 1_800_000_000L
    private fun capture() = JSONObject().put("kind", "command").put("message", CaptureRequest.MESSAGE).put("hass_confirm_id", receipt)
        .put("data", JSONObject().put("request_id", rid).put("issued_at", issued))

    @Test fun screenshotsRequireFreshStrictInputAndIndependentCurrentConsent() {
        val message = capture()
        val config = Configuration(site, DisplayMode(kiosk = true), "sealed", "wifi:Home",
            installId = "hook", reports = true, commands = true)
        assertNull(config.destination(message, true, true, true))
        val enabled = config.copy(capture = true)
        assertEquals(Destination.CAPTURE.takeIf { Product.kiosk }, enabled.destination(message, true, false, false))
        assertNull(enabled.destination(message, false, true, true))
        for (off in listOf(enabled.copy(installId = "other"), enabled.copy(dashboard = site.withPath("/admin")!!),
            enabled.copy(credential = ""), enabled.copy(network = null), enabled.copy(reports = false),
            enabled.copy(capture = false))) assertNull(off.destination(message, true, true, true))
        val http = Configuration(checkNotNull(Dashboard.forSetup("http://10.0.0.5")), DisplayMode(kiosk = true),
            "sealed", "wifi:Home", installId = "hook", reports = true, capture = true)
        assertNull(http.destination(message, true, true, true))
        assertEquals(Destination.CAPTURE.takeIf { Product.kiosk }, http.copy(localAccess = true, capture = true)
            .destination(message, true, false, false))
        assertNull(CaptureRequest.parse(message, issued + 31))
        assertNull(CaptureRequest.parse(message, issued - 11))
        assertNull(CaptureRequest.parse(capture().put("hass_confirm_id", "bad"), issued))
        for ((key, value) in listOf("request_id" to rid.uppercase(), "issued_at" to issued.toString(),
            "url" to "https://outside.example", "handler_id" to 1, "webhook_id" to "wrong")) {
            val invalid = capture()
            invalid.getJSONObject("data").put(key, value)
            assertNull(CaptureRequest.parse(invalid, issued))
        }
        for (active in listOf(true, false)) {
            val fields = Status(null, null, true, true, capture = active).fields()
            assertEquals(active, fields.getBoolean("dashboard_capture"))
        }
    }

    @Test fun leavingKioskRevokesCaptureAndInvalidatesPendingRequestsEvenWithStalePrefs() {
        val kiosk = DisplayMode(kiosk = true)
        val saved = Configuration(site, kiosk, "session", "wifi:home", installId = "hook",
            reports = true, commands = true, capture = true)
        val phone = saved.copy(display = DisplayMode())
        assertEquals(Product.kiosk, saved.capture)
        assertTrue(!phone.controlsEnabled)
        assertTrue(!phone.capture && !phone.sameDelivery(saved))
        assertNull(phone.destination(capture(), true, true, true))
        val app = org.robolectric.RuntimeEnvironment.getApplication()
        val store = SettingsStore(app)
        store.save(phone)
        val prefs = app.getSharedPreferences("view", 0)
        assertTrue(!prefs.getBoolean("dashboardCapture", true))
        prefs.edit().putBoolean("dashboardCapture", true).apply()
        val stale = checkNotNull(store.read())
        assertTrue(!stale.capture && !stale.copy(display = kiosk, capture = true).capture)
        assertTrue(!Status.read(app, stale, "Dashboard").capture)
        val again = stale.copy(display = kiosk)
        assertNull(again.destination(capture(), true, true, false))
        assertEquals(Destination.CAPTURE.takeIf { Product.kiosk }, again.copy(capture = true).destination(capture(), true, false, false))
    }

    private fun protectionRequest() = JSONObject().put("kind", "command").put("message", "view_maintenance")
        .put("hass_confirm_id", receipt).put("data", JSONObject()
            .put("command", "kiosk_protection").put("issued_at", java.time.Instant.now().epochSecond)
            .put("request_id", rid).put("value", 1))

    @Test fun protectionIsSeparateFromNotificationsAndGenericMaintenance() {
        val prefs = org.robolectric.RuntimeEnvironment.getApplication().getSharedPreferences("remote-checks", 0)
        val action = checkNotNull(ProtectionCommand.parse(protectionRequest()))
        assertTrue(action.consume(prefs))
        assertTrue(!action.consume(prefs))
        for (invalid in listOf("1", true, -1, 2, 1.01))
            assertNull(ProtectionCommand.parse(protectionRequest().also { it.getJSONObject("data").put("value", invalid) }))
        for ((key, value) in listOf("pin" to "0", "issued_at" to action.issued - 11, "issued_at" to action.issued + 30,
            "request_id" to "wrong")) assertNull(ProtectionCommand.parse(protectionRequest().also {
                it.getJSONObject("data").put(key, value)
            }))
        assertNull(ProtectionCommand.parse(protectionRequest().put("kind", "notification")))
        assertNull(com.smartqasa.view.mobile.Gate(prefs).accept(protectionRequest(), action.issued))
    }

    @Test fun onlyNegotiatedSubscriptionWithFreshGrantMayConfirmAndApplyOnce() = runBlocking {
        val protect = protectionRequest()
        val wire = Fixture(
            """{"id":3,"type":"result","success":true}""",
            """{"id":1,"type":"event","event":$protect}""",
            """{"id":2,"type":"event","event":$protect}""",
            """{"id":91,"type":"result","success":true}""",
            """{"id":4,"type":"result","success":true}""")
        var eligible = true
        val push = subscribed(wire, true) { eligible }
        val granted = Status(null, null, true, true, protection = false, remoteProtection = true).fields()
        val report = launch(start = CoroutineStart.UNDISPATCHED) { push.report(JSONObject().put("status", granted)) }
        val event = push.nextConfirmed()
        report.join()
        assertEquals(4, wire.sent.size)
        assertEquals("smartqasa_view/v1/report", wire.sent[2].getString("type"))
        val confirm = wire.sent.last()
        assertEquals(receipt, confirm.getString("confirm_id"))
        assertEquals(rid, confirm.getString("request_id"))
        assertEquals(1, confirm.getInt("value"))
        assertTrue(push.changing && push.authorized(event))
        assertTrue(!push.authorized(JSONObject(event.toString())))
        eligible = false
        assertTrue(!push.authorized(event))
        eligible = true
        assertTrue(!subscribed(Fixture(), true) { true }.authorized(event))
        push.finished()
        assertTrue(!push.changing && !push.authorized(event))
    }

    @Test fun noLegacyOrUnsolicitedProtectionAndDeniedConfirmCannotUnlock() = runBlocking {
        for (mode in listOf("legacy", "denied", "withdrawn", "unreported", "wrong-device")) {
            val protect = protectionRequest()
            val wire = Fixture()
            val push = subscribed(wire, mode != "legacy") { mode != "withdrawn" }
            if (mode != "unreported") {
                wire.replies.add(JSONObject("""{"id":3,"type":"result","success":true}"""))
                launch(start = CoroutineStart.UNDISPATCHED) {
                    push.report(JSONObject().put("status", Status(null, null, true, true,
                        protection = false, remoteProtection = true).fields()))
                }
            }
            val socket = if (mode == "wrong-device") 8 else 2
            wire.replies.add(JSONObject("""{"id":$socket,"type":"event","event":$protect}"""))
            wire.replies.add(JSONObject("""{"id":4,"type":"result","success":false}"""))
            wire.replies.add(JSONObject("""{"id":2,"type":"event","event":{"kind":"revoked"}}"""))
            assertEquals(ViewError.REVOKED, assertFailsWith<ViewFailure> { push.nextConfirmed() }.reason)
            assertEquals(mode == "denied", wire.sent.any { it.has("confirm_id") })
            assertTrue(!push.changing && !push.authorized(protect))
        }
    }

    @Test fun captureClaimCorrelatesResultAndPreservesInterleavedMessages() = runBlocking {
        val wire = Fixture(
            """{"type":"event","id":2,"event":${capture()}}""",
            """{"type":"result","id":3,"success":true}""",
            """{"type":"event","id":2,"event":{"kind":"notification","message":"other","hass_confirm_id":"${"c".repeat(32)}"}}""",
            """{"type":"result","id":5,"success":true}""",
            """{"type":"result","id":9,"success":true,"result":{"handler_id":4,"request_id":"$rid"}}""",
            """{"type":"result","id":4,"success":true,"result":{"handler_id":255,"request_id":"$rid"}}""")
        val push = subscribed(wire)
        val request = checkNotNull(CaptureRequest.parse(push.nextConfirmed(), issued))
        val handler = checkNotNull(push.claim(request))
        assertEquals(255, handler)
        assertEquals("smartqasa_view/v1/capture_claim", wire.sent[3].getString("type"))
        assertEquals(receipt, wire.sent[3].getString("confirm_id"))
        assertTrue(!wire.sent[3].has("webhook_id"))
        assertEquals(listOf(1, 2, 3, 4, 5), wire.sent.map { it.getInt("id") })
        assertNull(push.claim(request))
        assertEquals("other", push.nextConfirmed().getString("message"))
        val header = byteArrayOf(255.toByte()) + rid.toByteArray()
        push.reply(request, handler, null)
        assertContentEquals(header, wire.audio.single())
        assertContentEquals(header + byteArrayOf(1, 2), request.frame(handler, byteArrayOf(1, 2)))
        assertFailsWith<IllegalArgumentException> { request.frame(handler, ByteArray(524289)) }
        Unit
    }

    @Test fun unknownClaimsMismatchedIdsAndOutOfRangeHandlersAreRejected() = runBlocking {
        for (answer in listOf("""{"handler_id":1,"request_id":"other"}""",
            """{"handler_id":256,"request_id":"$rid"}""", """{"handler_id":0,"request_id":"$rid"}""",
            """{"handler_id":"1","request_id":"$rid"}""", "null")) {
            val wire = Fixture("""{"type":"result","id":3,"success":${answer != "null"},"result":$answer}""")
            assertNull(subscribed(wire).claim(checkNotNull(CaptureRequest.parse(capture(), issued))))
            assertTrue(wire.audio.isEmpty())
        }
    }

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
            transport.binary(Pipeline.audio(id, byteArrayOf(0, 0, 1, 0)))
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
