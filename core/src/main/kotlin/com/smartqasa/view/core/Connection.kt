package com.smartqasa.view.core

import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.UUID

/** WebView intercepts this HTTPS return locally. There is no exported Android callback. */
class Authorization(val home: Dashboard) {
    private val state = UUID.randomUUID().toString()
    private var consumed = false
    val url = home.origin + "/auth/authorize?response_type=code" +
        "&client_id=" + encode(CLIENT) + "&redirect_uri=" + encode(RETURN) + "&state=" + state

    fun consume(url: String): String? {
        if (consumed || !url.startsWith("$RETURN?") || url.length > 4096) return null
        val fields = runCatching {
            val uri = URI(url)
            if (uri.rawFragment != null) return null
            uri.rawQuery.split('&').map {
                URLDecoder.decode(it.substringBefore('='), "UTF-8") to
                    URLDecoder.decode(it.substringAfter('=', ""), "UTF-8")
            }
        }.getOrNull() ?: return null
        if (fields.singleOrNull { it.first == "state" }?.second != state ||
            fields.any { it.first == "error" }) return null
        val code = fields.singleOrNull { it.first == "code" }?.second ?: return null
        if (code.isBlank() || code.any { it.isISOControl() }) return null
        consumed = true
        return code
    }

    companion object {
        const val CLIENT = "https://github.com/smartqasa/view-android"
        const val RETURN = "$CLIENT/auth-callback"
        fun encode(text: String): String = URLEncoder.encode(text, "UTF-8")
    }
}

/** Only Home Assistant's registration response can suggest a second origin. */
fun linkOrigin(input: String?): String? {
    val site = Dashboard.forSetup(input ?: return null) ?: return null
    return site.origin.takeIf {
        site.path == "/" && it.matches(Regex("https://[a-z0-9-]+\\.ui\\.nabu\\.casa"))
    }
}

object HomeNetwork {
    const val WIFI = "wifi:"
    const val VPN = "vpn"
    const val ETHERNET = "ethernet"
    const val ANY = "any"

    fun wifi(name: String?): String? = name?.takeIf {
        it.isNotBlank() && it != "<unknown ssid>" && it.none(Char::isISOControl)
    }?.let { WIFI + it }

    fun route(home: Dashboard, policy: String?, network: String?, link: String?): Dashboard? {
        // A missing policy is the original, single-address web profile or an HTTPS-only connection.
        val atHome = network != null && network != ANY && network == policy
        if (link != null && !atHome) {
            return linkOrigin(link)?.let { Dashboard.forSetup(it + home.path) }
        }
        if (home.usesHttp && policy != null && policy != ANY && !atHome) return null
        return home
    }
}
