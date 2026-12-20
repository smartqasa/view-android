package com.smartqasa.view.core

/** A suggestion only. Discovery never opens a page or saves a setting. */
class NearbyHome private constructor(val name: String, val address: String) {
    companion object {
        private val unsafeCharacters = Regex("[\\p{C}\\p{Zl}\\p{Zp}]")

        fun fromService(name: String, ipv4: String, port: Int, internalUrl: String?): NearbyHome? {
            val safeName = name.replace(unsafeCharacters, "").trim().take(60)
            if (safeName.isEmpty() || port !in 1..65535) return null
            val local = Dashboard.parse("http://$ipv4:$port") ?: return null
            if (!ipv4.matches(Regex("[0-9.]+")) || ipv4.startsWith("127.")) return null

            // Never follow a service's advertised URL or substitute HTTP for advertised HTTPS.
            val address = if (internalUrl.isNullOrBlank()) {
                local.origin
            } else {
                val hint = Dashboard.parse(internalUrl) ?: return null
                val scheme = if (hint.usesHttp) "http" else "https"
                val candidate = Dashboard.parse("$scheme://$ipv4:$port") ?: return null
                if (!hint.usesHttp && hint.origin != candidate.origin) return null
                candidate.origin
            }
            return NearbyHome(safeName, address)
        }
    }
}
