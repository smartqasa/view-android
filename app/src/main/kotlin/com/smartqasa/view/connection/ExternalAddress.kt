package com.smartqasa.view.connection

import com.smartqasa.view.Configuration
import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.core.linkOrigin
import java.net.URI

/** Accept a custom domain only from the signed-in home's network/url cloud field.
 * A manual HTTPS address or the external field does not establish Cloud membership. */
internal fun serverCloudOrigin(input: String?): String? {
    val url = externalOrigin(input) ?: return null
    linkOrigin(url)?.let { return it }
    val site = Dashboard.forSetup(url) ?: return null
    val uri = URI(url)
    val host = uri.host ?: return null
    // Custom HA Cloud domains are DNS names served on the default HTTPS port.
    if (site.local || uri.port != -1 || '.' !in host || ':' in host ||
        host.substringAfterLast('.').none { it.isLetter() }) return null
    if (".nabu.casa." in host || host.endsWith(".nabu.casa") || host == "nabu.casa") return null
    return url
}

/** An explicitly entered HTTPS server, never an address offered by discovery. */
internal fun externalOrigin(input: String?): String? {
    val raw = input?.trim() ?: return null
    if (!raw.startsWith("https://", ignoreCase = true)) return null
    val site = Dashboard.forSetup(raw) ?: return null
    return site.origin.takeIf { site.path == "/" }
}

/** Keep the registration keyed to the original home when its external address changes. */
internal fun Configuration.forRemoteAddress(origin: String?, always: Boolean, cloud: Boolean = false): Configuration {
    check(canEditServer)
    val next = origin?.let { requireNotNull(externalOrigin(it)) }?.takeUnless { it == primaryExternal }
    val external = next ?: primaryExternal
    if (cloud) require(serverCloudOrigin(external) != null)
    val useCloud = cloud || linkOrigin(external) != null
    val previous = if (useCloud) {
        if (this.cloud) previousExternal else remote ?: primaryExternal
    } else null
    if (next == remote) return copy(alwaysRemote = always, cloud = useCloud, previousExternal = previous)
    val sealed = if (credential.isNullOrBlank()) credential
        else Vault.seal(openCredential(), dashboard.origin, next, internalOrigin)
    val updated = copy(credential = sealed, remote = next, alwaysRemote = always, previousExternal = previous,
        cloud = useCloud)
    // A normal credential replacement clears LAN access. Here only the approved
    // origins were re-sealed, with the same home, refresh token and network rule.
    return if (localAccess) updated.copy(localAccess = true) else updated
}
