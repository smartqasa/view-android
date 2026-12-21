package com.smartqasa.view.apps

import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

internal data class AppSnapshot(val app: String, val version: String, val code: Long, val signer: String,
    val label: String, val firstInstall: Long, val lastUpdate: Long, val uid: Int) {
    fun fields(key: String) = JSONObject().put("item_id", key).put("package_name", app)
        .put("version_name", version).put("version_code", code).put("label", label).put("signer_sha256", signer)
}

/** One short-lived list per signed session. Only the random item key can select an entry. */
internal class AppSelection(val id: String, items: List<AppSnapshot>, now: Long) {
    private val entries = items.associateBy { UUID.randomUUID().toString().replace("-", "") }
    private val expires = now + 120_000L

    init {
        requireApk(items.size <= 512, "too_large")
        requireApk(items.map { it.app }.toSet().size == items.size && id.matches(Regex("[0-9a-f]{32}")))
    }

    fun frame(handler: Int): ByteArray {
        requireApk(handler in 1..255)
        val array = JSONArray()
        entries.forEach { (key, item) -> array.put(item.fields(key)) }
        val data = JSONObject().put("apps", array).toString().toByteArray()
        requireApk(data.size <= 524_288, "too_large")
        return byteArrayOf(handler.toByte()) + id.toByteArray(Charsets.US_ASCII) + data
    }

    fun resolve(list: String, key: String, now: Long): AppSnapshot {
        requireApk(id == list && now < expires, "denied")
        return entries[key] ?: throw Refusal("denied")
    }
}
