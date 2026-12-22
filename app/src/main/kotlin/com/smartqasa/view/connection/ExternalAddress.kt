package com.smartqasa.view.connection

import com.smartqasa.view.Configuration
import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.core.linkOrigin

/** An explicitly entered HTTPS server, never an address offered by discovery. */
internal fun externalOrigin(input: String?): String? {
    val raw = input?.trim() ?: return null
    if (!raw.startsWith("https://", ignoreCase = true)) return null
    val site = Dashboard.forSetup(raw) ?: return null
    return site.origin.takeIf { site.path == "/" }
}

/** Keep the registration keyed to the original home when its external address changes. */
internal fun Configuration.forRemoteAddress(origin: String?, always: Boolean): Configuration {
    check(canEditServer)
    val next = origin?.let { requireNotNull(externalOrigin(it)) }?.takeUnless { it == primaryExternal }
    if (next == remote) return copy(alwaysRemote = always)

    val previous = if (linkOrigin(next ?: primaryExternal) != null)
        remote?.takeIf { linkOrigin(it) == null } ?: previousExternal else null
    val sealed = if (credential.isNullOrBlank()) credential
        else Vault.seal(openCredential(), dashboard.origin, next, internalOrigin)
    val updated = copy(credential = sealed, remote = next, alwaysRemote = always, previousExternal = previous)
    // A normal credential replacement clears LAN access. Here only the approved
    // origins were re-sealed, with the same home, refresh token and network rule.
    return if (localAccess) updated.copy(localAccess = true) else updated
}
