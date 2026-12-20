package com.smartqasa.view.mobile

import com.smartqasa.view.connection.ChannelIO
import org.json.JSONObject

/** Receipts are correlated with this authenticated subscription. Never run on an unconfirmed delivery. */
internal class PushChannel(private val wire: ChannelIO, private val hook: String) {
    private var sequence = 1
    private val pending = mutableMapOf<Int, JSONObject>()

    suspend fun subscribe() {
        wire.send(JSONObject().put("id", 1).put("type", "mobile_app/push_notification_channel")
            .put("webhook_id", hook).put("support_confirm", true))
        val result = wire.read()
        check(result.optString("type") == "result" && result.optInt("id") == 1 && result.optBoolean("success"))
    }

    suspend fun nextConfirmed(): JSONObject {
        while (true) {
            val packet = wire.read()
            val id = packet.optInt("id")
            when (packet.optString("type")) {
                "event" -> {
                    if (id != 1) continue
                    val event = packet.getJSONObject("event")
                    val receipt = event.optString("hass_confirm_id")
                    if (!receipt.matches(Regex("[a-fA-F0-9]{32}"))) continue
                    check(pending.size < 16)
                    pending[++sequence] = event
                    wire.send(JSONObject().put("type", "mobile_app/push_notification_confirm")
                        .put("id", sequence).put("webhook_id", hook).put("confirm_id", receipt))
                }
                "result" -> {
                    val event = pending.remove(id) ?: continue
                    if (packet.optBoolean("success")) return event
                }
            }
        }
    }
}
