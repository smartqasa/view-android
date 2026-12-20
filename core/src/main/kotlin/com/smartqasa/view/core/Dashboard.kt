package com.smartqasa.view.core

import java.net.URI
import java.net.URISyntaxException

enum class Navigation { IN_VIEW, ASK_BROWSER, BLOCK }

/** A single trusted web origin. Paths, queries and fragments belong to the HA frontend. */
class Dashboard private constructor(
    val url: String,
    val origin: String,
    val usesHttp: Boolean,
    val local: Boolean,
) {
    val path get() = url.removePrefix(origin)

    fun withPath(input: String): Dashboard? {
        val route = input.trim().ifEmpty { "/" }
        if (!route.startsWith('/') || route.startsWith("//")) return null
        return forSetup(origin + route)?.takeIf { it.origin == origin }
    }

    fun forFrontend(): String {
        val base = url.substringBefore('#')
        val suffix = url.removePrefix(base)
        return base + (if ('?' in base) "&" else "?") + "external_auth=1" + suffix
    }

    fun navigate(target: String, kiosk: Boolean, userGesture: Boolean): Navigation {
        val link = parse(target) ?: return Navigation.BLOCK
        return when {
            link.origin == origin -> Navigation.IN_VIEW
            !kiosk && userGesture && !link.usesHttp -> Navigation.ASK_BROWSER
            else -> Navigation.BLOCK
        }
    }

    companion object {
        /** A pasted remote address without a protocol always defaults to HTTPS. */
        fun forSetup(input: String): Dashboard? {
            val text = input.trim()
            if (text.isEmpty() || text.startsWith('/')) return null
            val site = parse(if ("://" in text) text else "https://$text") ?: return null
            val uri = URI(site.url)
            if (uri.host.equals("account.nabucasa.com", ignoreCase = true)) return null
            if (uri.path.startsWith("/auth/") || uri.path.startsWith("/api/") ||
                sensitive.containsMatchIn(uri.query.orEmpty()) ||
                sensitive.containsMatchIn(uri.fragment.orEmpty())) return null
            return site
        }

        private val sensitive = Regex(
            "(^|[?&#])(access_token|refresh_token|token|authSig|api_password|password|code|external_auth|auth_callback)=",
            RegexOption.IGNORE_CASE,
        )
        private val label = Regex("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?")
        private val ipv6 = Regex("\\[[a-f0-9:.]+]")

        fun parse(input: String): Dashboard? {
            val text = input.trim()
            if (text.any { it == '\\' || it.isISOControl() || it.isWhitespace() }) return null
            val uri = try {
                URI(text)
            } catch (_: URISyntaxException) {
                return null
            }
            val scheme = uri.scheme?.lowercase() ?: return null
            if (scheme != "https" && scheme != "http") return null
            val host = uri.host?.lowercase() ?: return null
            val port = uri.port
            if (port != -1 && port !in 1..65535) return null

            // Reject user info, escaped authorities and ambiguous ports across URI parsers.
            val authority = host + if (port == -1) "" else ":$port"
            if (uri.rawAuthority?.lowercase() != authority) return null
            val parts = host.split('.')
            val ip = parts.mapNotNull { it.toIntOrNull() }
            val ipv4 = ip.size == 4 && ip.all { it in 0..255 } && ip.joinToString(".") == host
            val dns = host.length <= 253 && parts.all { label.matches(it) } &&
                parts.last().any { it in 'a'..'z' } && !parts.last().startsWith("0x")
            if (!dns && !ipv4 && !ipv6.matches(host)) return null

            val local = host == "localhost" || host == "[::1]" || host.endsWith(".local") ||
                (ipv4 && (ip[0] == 10 || ip[0] == 127 ||
                    (ip[0] == 172 && ip[1] in 16..31) || (ip[0] == 192 && ip[1] == 168)))
            if (scheme == "http" && !local) return null

            val defaultPort = if (scheme == "https") 443 else 80
            val origin = "$scheme://$host" + if (port == -1 || port == defaultPort) "" else ":$port"
            val path = uri.rawPath.orEmpty().ifEmpty { "/" }
            val query = uri.rawQuery?.let { "?$it" }.orEmpty()
            val fragment = uri.rawFragment?.let { "#$it" }.orEmpty()
            return Dashboard(origin + path + query + fragment, origin, scheme == "http", local)
        }
    }
}
