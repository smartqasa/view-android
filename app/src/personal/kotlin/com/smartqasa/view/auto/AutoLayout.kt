package com.smartqasa.view.auto

import org.json.JSONArray
import org.json.JSONObject

internal data class AutoLayout(val revision: Int, val tabs: List<AutoTab>)

internal data class AutoTab(val title: String, val icon: String, val mode: String, val items: List<AutoItem>)

internal data class AutoItem(
    val entity: String,
    val label: String,
    val icon: String,
    val action: String,
    val confirm: Boolean,
    val state: String,
    val display: String,
    val available: Boolean,
    val deviceClass: String,
) {
    // Still enforce the driving control allowlist if a home supplies a malformed layout.
    val actionable: Boolean get() = available && when (entity.substringBefore('.')) {
        "cover" -> action in setOf("toggle", "open", "close") && state in setOf("open", "closed")
        "light", "switch" -> action in setOf("toggle", "on", "off") && state in setOf("on", "off")
        "scene" -> action == "run" && state != "unavailable"
        "script" -> action == "run" && state == "off"
        else -> false
    }
}

private fun JSONObject.text(key: String, limit: Int, optional: Boolean = false): String {
    val value = get(key) as String
    require(value.codePointCount(0, value.length) <= limit && (optional || value.isNotBlank()))
    require(value.none { it.isISOControl() || it.category == CharCategory.FORMAT })
    return value
}

private fun <T> JSONArray.entries(range: IntRange, read: (JSONObject) -> T): List<T> {
    require(length() in range)
    return List(length()) { read(getJSONObject(it)) }
}

internal fun readAutoLayout(data: JSONObject): AutoLayout {
    val revision = data.get("revision") as Int
    require(revision >= 0)
    val tabs = data.getJSONArray("tabs").entries(if (revision == 0) 0..0 else 2..4) { tab ->
        val mode = tab.text("mode", 4)
        require(mode == "grid" || mode == "list")
        val items = tab.getJSONArray("items").entries(0..6) { item ->
            val available = item.get("available") as Boolean
            val entity = item.text("entity", 255, optional = !available)
            val action = item.text("action", 6)
            val raw = item.get("state") as String
            require(raw.codePointCount(0, raw.length) <= 255)
            AutoItem(entity, item.text("label", 24), item.text("icon", 32), action,
                item.get("confirm") as Boolean, raw, item.text("display", 32, optional = true),
                available, item.text("device_class", 64, optional = true))
        }
        AutoTab(tab.text("title", 14), tab.text("icon", 32), mode, items)
    }
    return AutoLayout(revision, tabs)
}

/** The phone can only refer to a slot in the exact layout it displayed. */
internal fun AutoLayout.tapFields(tab: Int, item: Int, confirmed: Boolean): JSONObject {
    val control = tabs.getOrNull(tab)?.items?.getOrNull(item)
    if (control == null || !control.actionable || (control.confirm && !confirmed))
        throw AutoFailure("Refresh the controls and try again.")
    return JSONObject().put("revision", revision).put("tab", tab).put("item", item)
        .put("state", control.state).put("confirmed", confirmed)
}
