package com.smartqasa.view.assist

import com.smartqasa.view.connection.ChannelIO
import com.smartqasa.view.core.Dashboard
import org.json.JSONObject

internal object Pipeline {
    data class Choice(val id: String, val name: String)

    fun choice(raw: JSONObject): Choice? {
        val id = raw.opt("id") as? String ?: return null
        val name = (raw.opt("name") as? String)?.trim() ?: return null
        if (!id.matches(Regex("[a-zA-Z0-9_-]{1,128}")) || name.isBlank() ||
            name.any { it.isISOControl() }) return null
        return Choice(id, name.take(100))
    }

    suspend fun list(wire: ChannelIO): JSONObject? {
        wire.send(JSONObject().put("id", 1).put("type", "assist_pipeline/pipeline/list"))
        val packet = wire.read()
        return packet.optJSONObject("result")?.takeIf {
            packet.opt("id") == 1 && packet.opt("type") == "result" && packet.opt("success") == true
        }
    }

    fun choices(result: JSONObject): List<Choice> {
        val pipelines = result.optJSONArray("pipelines") ?: return emptyList()
        return (0 until minOf(128, pipelines.length())).mapNotNull {
            pipelines.optJSONObject(it)?.let(::choice)
        }.distinctBy { it.id }
    }

    fun start(input: String?, conversation: String?, speak: Boolean, pipeline: String? = null,
        deviceId: String? = null): JSONObject {
        val voice = input == null
        return JSONObject().put("id", 2).put("type", "assist_pipeline/run")
            .put("start_stage", if (voice) "stt" else "intent")
            .put("end_stage", if (voice && speak) "tts" else "intent")
            .put("input", if (voice) JSONObject().put("sample_rate", 16000) else JSONObject().put("text", input))
            .put("conversation_id", conversation)
            .put("pipeline", pipeline)
            .put("device_id", deviceId)
    }

    fun canSpeak(result: JSONObject, pipelineId: String? = null): Boolean {
        val selected = pipelineId ?: result.optString("preferred_pipeline")
        val pipelines = result.optJSONArray("pipelines") ?: return false
        for (i in 0 until pipelines.length()) {
            val pipeline = pipelines.optJSONObject(i) ?: continue
            if (pipeline.optString("id") == selected) {
                return !pipeline.isNull("tts_engine") && pipeline.optString("tts_engine").isNotBlank()
            }
        }
        return false
    }

    fun audio(handler: Int, bytes: ByteArray = byteArrayOf()): ByteArray {
        require(handler in 0..255 && bytes.size % 2 == 0)
        return byteArrayOf(handler.toByte()) + bytes
    }

    fun reply(output: JSONObject): String? =
        output.optJSONObject("response")?.optJSONObject("speech")?.optJSONObject("plain")
            ?.optString("speech")?.takeIf { it.isNotBlank() }

    fun speechUrl(site: Dashboard, input: String): String? {
        val url = if (input.startsWith('/') && !input.startsWith("//")) site.origin + input else input
        val audio = Dashboard.parse(url) ?: return null
        return audio.url.takeIf { audio.origin == site.origin && audio.path.startsWith("/api/tts_proxy/") }
    }
}
