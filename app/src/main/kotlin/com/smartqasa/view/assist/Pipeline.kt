package com.smartqasa.view.assist

import com.smartqasa.view.core.Dashboard
import org.json.JSONObject

internal object Pipeline {
    fun start(input: String?, conversation: String?, speak: Boolean, pipeline: String? = null): JSONObject {
        val voice = input == null
        return JSONObject().put("id", 2).put("type", "assist_pipeline/run")
            .put("start_stage", if (voice) "stt" else "intent")
            .put("end_stage", if (voice && speak) "tts" else "intent")
            .put("input", if (voice) JSONObject().put("sample_rate", 16000) else JSONObject().put("text", input))
            .put("conversation_id", conversation)
            .put("pipeline", pipeline)
    }

    fun canSpeak(result: JSONObject, pipelineId: String? = null): Boolean {
        val selected = pipelineId ?: result.optString("preferred_pipeline")
        val pipelines = result.optJSONArray("pipelines") ?: return false
        for (i in 0 until pipelines.length()) {
            val pipeline = pipelines.getJSONObject(i)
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
