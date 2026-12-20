package com.smartqasa.view.connection

import com.smartqasa.view.Configuration
import com.smartqasa.view.browser.Problem
import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.core.HomeNetwork
import com.smartqasa.view.core.linkOrigin
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import java.net.URI

internal val Configuration.canFindInternal: Boolean get() =
    !dashboard.usesHttp && !dashboard.local && linkOrigin(remote) != null && remote != dashboard.origin &&
        network?.startsWith(HomeNetwork.WIFI) == true && HomeNetwork.trusted(network) &&
        !credential.isNullOrBlank() && !webhook.isNullOrBlank()

/** Ask both saved HTTPS endpoints. Link can report a custom domain as its preferred cloud URL. */
internal suspend fun Configuration.internalAddress(
    routes: HomeRoutes,
    readUrls: suspend (Session) -> JSONObject = { it.networkUrls() },
): Dashboard {
    check(canFindInternal)
    val link = checkNotNull(linkOrigin(remote))
    val primary = Session(routes, this, dashboard)
    val viaLink = Session(routes, copy(network = null), checkNotNull(Dashboard.forSetup(link)))
    primary.checkRoute()
    try {
        val urls = readUrls(primary)
        primary.checkRoute()
        viaLink.checkRoute()
        val confirmed = readUrls(viaLink)
        primary.checkRoute()
        return verifiedInternal(this, urls, confirmed) ?: throw ConnectionFailure(Problem.LOCAL_ADDRESS)
    } catch (_: TimeoutCancellationException) {
        // A network timeout is a failed lookup. Explicit cancellation still closes setup.
        throw ConnectionFailure(Problem.SERVER)
    }
}

private suspend fun Session.networkUrls(): JSONObject {
    check(!site.usesHttp)
    return connected { socket ->
        withTimeout(12_000) {
            socket.send(JSONObject().put("id", 1).put("type", "network/url"))
            val response = socket.read()
            if (response.optInt("id") != 1 || response.optString("type") != "result" ||
                !response.optBoolean("success")) throw ConnectionFailure(Problem.LOCAL_ADDRESS)
            response.optJSONObject("result") ?: throw ConnectionFailure(Problem.LOCAL_ADDRESS)
        }
    }
}

internal fun verifiedInternal(saved: Configuration, urls: JSONObject, confirmed: JSONObject): Dashboard? {
    val primary = saved.dashboard
    if (!saved.canFindInternal ||
        listOf("internal", "external", "cloud").any { urls.optString(it) != confirmed.optString(it) } ||
        urls.optString("cloud").removeSuffix("/") !in setOf(primary.origin, saved.remote) ||
        urls.optString("external").removeSuffix("/") != primary.origin) return null
    val local = Dashboard.forSetup(urls.optString("internal")) ?: return null
    if (!local.isPrivateHttp() || local.path != "/") return null
    return local.withPath(primary.path)
}

private fun Dashboard.isPrivateHttp(): Boolean {
    if (!usesHttp || !local) return false
    // Dashboard already validates IPv4 octets and private ranges. Exclude loopback and mDNS.
    val host = URI(origin).host
    return host.matches(Regex("""[0-9]+(\.[0-9]+){3}""")) && !host.startsWith("127.")
}

/** Keep the existing registration and preferences. Both secrets are bound to their approved origins. */
internal fun Configuration.forInternalAddress(candidate: Dashboard): Configuration {
    check(canFindInternal && candidate.isPrivateHttp() && candidate.path == dashboard.path)
    fun rebind(value: String?, prefix: String = ""): String {
        val secret = Vault.open(checkNotNull(value), prefix + dashboard.origin, remote)
        return Vault.seal(secret, prefix + candidate.origin, remote)
    }
    return copy(dashboard = candidate, credential = rebind(credential), webhook = rebind(webhook, "hook:"))
}
