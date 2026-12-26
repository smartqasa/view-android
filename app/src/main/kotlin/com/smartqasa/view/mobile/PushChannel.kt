package com.smartqasa.view.mobile

import com.smartqasa.view.connection.ViewProtocol
import com.smartqasa.view.connection.ViewError
import com.smartqasa.view.connection.ViewFailure
import com.smartqasa.view.connection.viewResult
import android.os.SystemClock
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

internal data class CaptureRequest(val id: String, val receipt: String, val issued: Long) {
    fun fresh(now: Long) = issued in (now - 30)..(now + 10)

    fun frame(handler: Int, jpeg: ByteArray?): ByteArray {
        require(handler in 1..255 && (jpeg == null || jpeg.size in 1..MAX_BYTES))
        val bytes = ByteArray(33 + (jpeg?.size ?: 0))
        bytes[0] = handler.toByte()
        id.toByteArray(Charsets.US_ASCII).copyInto(bytes, 1)
        jpeg?.copyInto(bytes, 33)
        return bytes
    }

    companion object {
        const val MESSAGE = "view_capture_dashboard"
        const val MAX_BYTES = 524288
        const val MAX_EDGE = 1600
        private val identifier = Regex("[0-9a-f]{32}")
        fun parse(event: JSONObject, now: Long): CaptureRequest? {
            if (event.opt("kind") != "command" || event.opt("message") != MESSAGE) return null
            val data = event.optJSONObject("data") ?: return null
            if (data.length() != 2) return null
            val id = data.opt("request_id") as? String ?: return null
            val receipt = event.opt("hass_confirm_id") as? String ?: return null
            if (!identifier.matches(id) || !identifier.matches(receipt)) return null
            val issued = data.opt("issued_at")
            if (issued !is Long && issued !is Int) return null
            return CaptureRequest(id, receipt, (issued as Number).toLong()).takeIf { it.fresh(now) }
        }
    }
}

/** Receipts and capture claims share one sequence on this authenticated subscription. */
internal class PushChannel(private val protocol: ViewProtocol,
    private val eligible: () -> Boolean = { false },
    private val refresh: () -> Unit = {},
    private val reportResult: (Boolean) -> Unit = {},
    private val cameraReady: (CameraPopup) -> Boolean = { false },
    private val acceptEvent: (JSONObject) -> Boolean = { true },
    private val clock: () -> Long = SystemClock::elapsedRealtime) {
    private data class Pending(val event: JSONObject, val deadline: Long)
    private val pending = mutableMapOf<Int, Pending>()
    private val confirmed = ArrayDeque<JSONObject>()
    private val seen = linkedSetOf<String>()
    private val receipts = linkedSetOf<String>()

    init { require(protocol.subscription > 0) }

    var extension: DeliveryExtension? = null
    val deviceId get() = protocol.deviceId
    var zoneUpdate: ((JSONObject) -> Unit)? = null
    val supportsPermissions get() = protocol.supportsPermissions
    val supportsBatteryRetention get() = protocol.supportsBatteryRetention
    val supportsSensorUpdates get() = protocol.supportsSensorUpdates
    val supportsConnectionDiagnostics get() = protocol.offered(ConnectionPolicy.KEY)
    val sensors = SensorSignals()
    val supportsPhoneSensors get() = protocol.offered("phone_sensors_v2")
    val supportsProtection get() = protocol.supportsProtection
    private var locationId = 0
    private var locationAck: CompletableDeferred<JSONObject>? = null
    private val responses = mutableMapOf<Int, CompletableDeferred<Boolean>>()

    fun notificationStatus(receipt: String, status: String) {
        if (protocol.offered("notifications_v1")) protocol.send("notification_status",
            JSONObject().put("confirm_id", receipt).put("status", status))
    }

    // Clear All can dismiss many notifications together. Like status reports,
    // these one-way events neither occupy action reply slots nor get replayed.
    fun notificationCleared(receipt: String) {
        if (protocol.offered("notifications_v1") && protocol.offered("notifications_v2"))
            protocol.send("notification_cleared", JSONObject().put("confirm_id", receipt))
    }

    suspend fun notificationAction(receipt: String, action: String, reply: String?): Boolean {
        if (!protocol.offered("notifications_v1") || responses.size >= 8) return false
        val response = CompletableDeferred<Boolean>()
        val fields = JSONObject().put("confirm_id", receipt).put("action", action)
        if (reply != null) fields.put("reply_text", reply)
        val id = protocol.send("notification_action", fields)
        responses[id] = response
        return try {
            withTimeoutOrNull(5_000) { response.await() } == true
        } finally { responses.remove(id) }
    }

    // Location has an independent reply slot. A fix must never renew a Kiosk grant.
    suspend fun fix(location: JSONObject) {
        check(locationAck == null)
        val reply = CompletableDeferred<JSONObject>()
        locationAck = reply
        try {
            locationId = protocol.send("report", JSONObject().put("location", location))
            val packet = withTimeoutOrNull(8_000) { reply.await() } ?: throw ViewFailure(ViewError.UNAVAILABLE)
            packet.viewResult(locationId)
        } finally { locationAck = null }
    }

    fun disconnected() {
        locationAck?.completeExceptionally(ViewFailure(ViewError.UNAVAILABLE))
        responses.values.toList().forEach { it.complete(false) }
        responses.clear()
    }

    private var reportId = 0
    private var reportAck: CompletableDeferred<JSONObject>? = null
    private var rejected = false
    private var grantUntil = 0L
    private var protection: Pending? = null
    private var accepted = false
    val changing get() = protection != null

    // The reader below is the only consumer of this socket. All sends and state
    // transitions run on Main, even when sampling hardware off the main thread.
    suspend fun report(fields: JSONObject): Boolean {
        val accepted = sendReport(fields)
        reportResult(accepted)
        // Keep notifications flowing. Withdraw once for an invalid foreground sample,
        // then let the caller resample current choices instead of replaying the payload.
        if (!accepted && !rejected && !fields.isNull("status")) {
            sendReport(JSONObject().put("status", JSONObject.NULL))
        }
        rejected = !accepted
        return accepted
    }

    private suspend fun sendReport(fields: JSONObject): Boolean {
        check(!changing && reportAck == null)
        val ack = CompletableDeferred<JSONObject>()
        reportAck = ack
        reportId = protocol.send("report", fields)
        val granted = supportsProtection &&
            fields.optJSONObject("status")?.opt("view_remote_kiosk_protection") == true
        grantUntil = 0L
        val packet = withTimeoutOrNull(12_000) { ack.await() } ?: throw ViewFailure(ViewError.UNAVAILABLE)
        try {
            val result = packet.viewResult(reportId)
            if (result.has("zones")) zoneUpdate?.invoke(result)
        } catch (error: ViewFailure) {
            if (error.reason == ViewError.INVALID_REPORT) return false
            throw error
        }
        if (granted) grantUntil = clock() + 270_000
        return true
    }

    fun authorized(event: JSONObject): Boolean {
        val action = protection ?: return false
        return accepted && action.event === event && clock() < action.deadline && eligible()
    }

    fun finished() {
        protection = null
        accepted = false
        grantUntil = 0L
        refresh()
    }

    private suspend fun receive(claim: Int? = null): JSONObject? {
        val deadline = pending.values.minOfOrNull { it.deadline }
        val packet = if (deadline == null) protocol.wire.read() else
            withTimeoutOrNull(deadline - clock()) { protocol.wire.read() }
                ?: throw ViewFailure(ViewError.UNAVAILABLE)
        val id = packet.opt("id") as? Int ?: return null
        when (packet.opt("type")) {
            "event" -> {
                if (id != protocol.subscription) return null
                val event = packet.optJSONObject("event") ?: return null
                if (extension?.event(event) == true) return null
                when (event.opt("kind")) {
                    "revoked" -> throw ViewFailure(ViewError.REVOKED)
                    "unavailable" -> throw ViewFailure(ViewError.UNAVAILABLE)
                    "replaced" -> throw ViewFailure(ViewError.REPLACED)
                    "command", "notification" -> Unit
                    else -> return null
                }
                if (!acceptEvent(event)) return null
                val receipt = event.opt("hass_confirm_id") as? String ?: return null
                if (!receipt.matches(Regex("[a-f0-9]{32}")) || !receipts.add(receipt)) return null
                if (receipts.size > 128) receipts.remove(receipts.first())
                if (event.opt("kind") == "command" && event.opt("message") == CameraPopup.MESSAGE) {
                    if (!protocol.supportsCameraPopup || !cameraReady(CameraPopup.parse(event) ?: return null))
                        return null
                }
                check(pending.size + confirmed.size < 16)
                val entry = Pending(event, clock() + 10_000)
                val fields = JSONObject().put("confirm_id", receipt)
                if (ProtectionCommand.matches(event)) {
                    val action = ProtectionCommand.parse(event)
                    if (!supportsProtection || changing) return null
                    if (action == null || clock() >= grantUntil || !eligible() || !seen.add(action.id)) {
                        refresh()
                        return null
                    }
                    if (seen.size > 128) seen.remove(seen.first())
                    fields.put("request_id", action.id).put("value", action.value)
                    protection = entry
                }
                pending[protocol.send("confirm", fields)] = entry
            }
            "result" -> {
                if (extension?.result(id, packet) == true) return null
                responses.remove(id)?.let {
                    it.complete(packet.opt("success") == true)
                    return null
                }
                if (id == locationId && locationAck != null) {
                    locationAck?.complete(packet)
                    return null
                }
                if (id == reportId && reportAck != null) {
                    val ack = reportAck
                    reportAck = null
                    ack?.complete(packet)
                    return null
                }
                if (id == claim) return packet
                val entry = pending.remove(id) ?: return null
                if (packet.opt("success") == true && clock() < entry.deadline) {
                    if (entry === protection) accepted = true
                    confirmed.addLast(entry.event)
                } else if (entry === protection) finished()
            }
        }
        return null
    }

    suspend fun nextConfirmed(): JSONObject {
        while (confirmed.isEmpty()) receive()
        return confirmed.removeFirst()
    }

    /** A notification can ask to claim a pending admin request. It cannot authorize pixels. */
    suspend fun claim(request: CaptureRequest): Int? {
        if (!seen.add(request.id)) return null
        if (seen.size > 128) seen.remove(seen.first())
        val id = protocol.send("capture_claim", JSONObject()
            .put("request_id", request.id).put("confirm_id", request.receipt))
        val packet = withTimeoutOrNull(5_000) {
            var response = receive(id)
            while (response == null) response = receive(id)
            response
        } ?: return null
        if (packet.opt("success") != true) return null
        val result = packet.optJSONObject("result") ?: return null
        if (result.opt("request_id") != request.id) return null
        return (result.opt("handler_id") as? Int)?.takeIf { it in 1..255 }
    }

    fun reply(request: CaptureRequest, handler: Int, jpeg: ByteArray?) {
        protocol.wire.binary(request.frame(handler, jpeg))
    }
}
