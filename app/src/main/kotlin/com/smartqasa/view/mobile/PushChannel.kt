package com.smartqasa.view.mobile

import com.smartqasa.view.connection.ChannelIO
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
            if (event.opt("message") != MESSAGE) return null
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
internal class PushChannel(private val wire: ChannelIO, private val hook: String) {
    private var sequence = 1
    private val pending = mutableMapOf<Int, JSONObject>()
    private val confirmed = ArrayDeque<JSONObject>()
    private val seen = linkedSetOf<String>()

    suspend fun subscribe() {
        wire.send(JSONObject().put("id", 1).put("type", "mobile_app/push_notification_channel")
            .put("webhook_id", hook).put("support_confirm", true))
        val result = wire.read()
        check(result.optString("type") == "result" && result.optInt("id") == 1 && result.optBoolean("success"))
    }

    private suspend fun receive(claim: Int? = null): JSONObject? {
        val packet = wire.read()
        val id = packet.opt("id") as? Int ?: return null
        when (packet.opt("type")) {
            "event" -> {
                if (id != 1) return null
                val event = packet.optJSONObject("event") ?: return null
                val receipt = event.opt("hass_confirm_id") as? String ?: return null
                if (!receipt.matches(Regex("[a-fA-F0-9]{32}"))) return null
                check(pending.size + confirmed.size < 16)
                pending[++sequence] = event
                wire.send(JSONObject().put("type", "mobile_app/push_notification_confirm")
                    .put("id", sequence).put("webhook_id", hook).put("confirm_id", receipt))
            }
            "result" -> {
                if (id == claim) return packet
                val event = pending.remove(id) ?: return null
                if (packet.opt("success") == true) confirmed.addLast(event)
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
        val id = ++sequence
        wire.send(JSONObject().put("type", "smartqasa_view/capture_claim").put("id", id)
            .put("webhook_id", hook).put("request_id", request.id).put("confirm_id", request.receipt))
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
        wire.binary(request.frame(handler, jpeg))
    }
}
