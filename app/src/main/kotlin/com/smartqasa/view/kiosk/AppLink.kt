package com.smartqasa.view.kiosk

/** Parse only a target, never deserialize intents, flags, grant URIs, extras or fallback URLs. */
internal data class AppLink(val app: String, val component: String?, val data: String? = null) {
    companion object {
        private val id = Regex("[A-Za-z][A-Za-z0-9_]*(?:\\.[A-Za-z][A-Za-z0-9_]*)+")
        private val activity = Regex("[A-Za-z_$][A-Za-z0-9_$]*(?:\\.[A-Za-z_$][A-Za-z0-9_$]*)+")
        private val scheme = Regex("[a-z][a-z0-9+.-]{0,47}")
        private val excluded = setOf("app", "intent", "android-app", "javascript", "http", "file",
            "content", "data", "tel", "sms", "smsto", "geo", "market", "mailto", "about", "blob")

        private fun target(path: String, data: String? = null): AppLink? {
            val app = path.substringBefore('/')
            if (app.length > 255 || !app.matches(id)) return null
            if ('/' !in path) return AppLink(app, null, data)
            val name = path.substringAfter('/').let { if (it.startsWith('.')) app + it else it }
            if (name.length > 512 || !activity.matches(name)) return null
            return AppLink(app, name, data)
        }

        fun parse(value: String): AppLink? {
            if (value.length !in 7..2048 || value.any { it !in '!'..'~' || it == '\\' }) return null
            if (value.startsWith("app://")) return target(value.removePrefix("app://"))
            if (!value.startsWith("intent:") || !value.endsWith(";end") || "#Intent;" !in value) return null
            val path = value.substringBefore("#Intent;").removePrefix("intent:")
            val fields = mutableMapOf<String, String>()
            for (part in value.substringAfter("#Intent;").removeSuffix(";end").split(';')) {
                val key = part.substringBefore('=')
                val arg = part.substringAfter('=', "")
                if (key !in setOf("package", "component", "scheme", "action") ||
                    arg.isEmpty() || fields.put(key, arg) != null) return null
            }
            if (fields["action"]?.let { it != "android.intent.action.VIEW" } == true) return null
            val entry = fields["component"] ?: fields["package"] ?: return null
            if (("component" in fields) != ('/' in entry)) return null
            val route = if (path.isEmpty() && "scheme" !in fields) null else {
                val protocol = fields["scheme"] ?: return null
                if (!protocol.matches(scheme) || protocol in excluded ||
                    !path.matches(Regex("//[A-Za-z0-9._-]+(?:/[A-Za-z0-9._~/-]*)?")) ||
                    ".." in path) return null
                "$protocol:$path"
            }
            return target(entry, route)?.takeIf { fields["package"] == null || it.app == fields["package"] }
        }
    }
}
