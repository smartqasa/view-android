package com.smartqasa.view.connection

import com.smartqasa.view.Configuration
import com.smartqasa.view.Product
import com.smartqasa.view.browser.Problem
import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.core.HomeNetwork
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import java.net.URI

internal val Configuration.canFindInternal get() = canEditInternal && HomeNetwork.trusted(network)

/** Ask the signed-in server once. Its answer is a suggestion, never permission to use a new origin. */
internal suspend fun Configuration.internalAddress(
    routes: HomeRoutes,
    readUrls: suspend (Session) -> JSONObject = { it.networkUrls() },
): Dashboard {
    val primary = Session.forLookup(routes, this)
    primary.checkRoute()
    try {
        val urls = readUrls(primary)
        primary.checkRoute()
        return internalCandidate(urls.opt("internal") as? String) ?: throw ConnectionFailure(Problem.LOCAL_ADDRESS)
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

/** Store a base URL only. Dashboard validates the authority and limits HTTP to local hosts. */
internal fun internalUrl(input: String?): Dashboard? {
    val raw = input?.trim() ?: return null
    if ("://" !in raw) return null
    val site = Dashboard.forSetup(raw) ?: return null
    if (site.path != "/") return null
    val host = URI(site.origin).host
    if (host == "localhost" || host == "[::1]" || host.startsWith("127.")) return null
    return site
}

internal fun Configuration.internalCandidate(input: String?): Dashboard? {
    if (!canFindInternal) return null
    val site = internalUrl(input) ?: return null
    if (site.origin == dashboard.origin || site.origin == remote) return null
    return site.withPath(dashboard.path)
}

/** A typed phone address can be saved from anywhere. Only the network rule selects it for use. */
internal fun Configuration.localReplacement(input: String?): Dashboard? {
    if (Product.kiosk || display.kiosk || !registered) return null
    val site = internalUrl(input) ?: return null
    if (site.origin == remote || site.origin == dashboard.origin && !dashboard.local) return null
    return site.withPath(dashboard.path)
}

internal fun Configuration.forLocalAddress(candidate: Dashboard): Configuration {
    check(localReplacement(candidate.origin)?.url == candidate.url)
    return bindInternal(candidate.origin.takeUnless { it == dashboard.origin })
}

/** Adding, replacing or clearing a home route keeps the installation keyed to the original server. */
internal fun Configuration.forInternalAddress(candidate: Dashboard?): Configuration {
    check(canEditInternal)
    if (candidate != null) check(internalCandidate(candidate.origin)?.url == candidate.url)
    return bindInternal(candidate?.origin)
}

private fun Configuration.bindInternal(origin: String?): Configuration {
    if (origin == internalOrigin) return this
    return copy(
        internalOrigin = origin,
        credential = Vault.seal(openCredential(), dashboard.origin, remote, origin),
    )
}
