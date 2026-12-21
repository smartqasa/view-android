package com.smartqasa.view.mobile

import com.smartqasa.view.connection.ViewProtocol
import com.smartqasa.view.connection.ViewError
import com.smartqasa.view.connection.ViewFailure
import android.os.SystemClock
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
    private val clock: () -> Long = SystemClock::elapsedRealtime) {
    private data class Pending(val event: JSONObject, val deadline: Long)
    private val pending = mutableMapOf<Int, Pending>()
    private val confirmed = ArrayDeque<JSONObject>()
    private val seen = linkedSetOf<String>()
    private val receipts = linkedSetOf<String>()

    init { require(protocol.subscription > 0) }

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
                when (event.opt("kind")) {
                    "revoked" -> throw ViewFailure(ViewError.REVOKED)
                    "unavailable" -> throw ViewFailure(ViewError.UNAVAILABLE)
                    "replaced" -> throw ViewFailure(ViewError.REPLACED)
                    "command", "notification" -> Unit
                    else -> return null
                }
                val receipt = event.opt("hass_confirm_id") as? String ?: return null
                if (!receipt.matches(Regex("[a-f0-9]{32}")) || !receipts.add(receipt)) return null
                if (receipts.size > 128) receipts.remove(receipts.first())
                check(pending.size + confirmed.size < 16)
                val entry = Pending(event, clock() + 10_000)
                pending[protocol.send("confirm", JSONObject().put("confirm_id", receipt))] = entry
            }
            "result" -> {
                if (id == claim) return packet
                val entry = pending.remove(id) ?: return null
                if (packet.opt("success") == true && clock() < entry.deadline) confirmed.addLast(entry.event)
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
