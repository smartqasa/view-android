package com.smartqasa.view.core

/** A suggestion only. Discovery never opens a page or saves a setting. */
class NearbyHome private constructor(val name: String, val address: String) {
    companion object {
        private val unsafeCharacters = Regex("[\\p{C}\\p{Zl}\\p{Zp}]")

        fun fromService(
            name: String, ipv4: String, port: Int, internalUrl: String?, externalUrl: String? = null,
        ): NearbyHome? {
            val safeName = name.replace(unsafeCharacters, "").trim().take(60)
            if (safeName.isEmpty() || port !in 1..65535) return null
            val local = Dashboard.parse("http://$ipv4:$port") ?: return null
            if (!ipv4.matches(Regex("[0-9.]+")) || ipv4.startsWith("127.")) return null

            // A named HTTPS endpoint must keep its hostname for certificate validation.
            // Display only its origin. Selecting a suggestion always needs explicit confirmation.
            val external = externalUrl?.let(Dashboard::forSetup)
            if (external != null && !external.usesHttp) return NearbyHome(safeName, external.origin)
            if (externalUrl?.startsWith("https:", true) == true) return null
            val address = if (internalUrl.isNullOrBlank()) {
                local.origin
            } else {
                val hint = Dashboard.forSetup(internalUrl) ?: return null
                if (hint.usesHttp) local.origin else hint.origin
            }
            return NearbyHome(safeName, address)
        }
    }
}
