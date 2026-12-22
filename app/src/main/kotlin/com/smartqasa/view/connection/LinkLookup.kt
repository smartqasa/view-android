package com.smartqasa.view.connection

import com.smartqasa.view.Configuration
import com.smartqasa.view.SettingsStore
import com.smartqasa.view.browser.Problem
import com.smartqasa.view.core.HomeNetwork
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull

/** A suggestion only. Missing Link, unavailable home and changed registration all leave settings intact. */
internal suspend fun Configuration.findHomeLink(routes: HomeRoutes): String? =
    findHomeLink(routes) { session, query -> session.connected { query(it) } }

internal suspend fun Configuration.findHomeLink(
    routes: HomeRoutes,
    connect: suspend (Session, suspend (ChannelIO) -> String?) -> String?,
): String? {
    if (!canEditServer) return null
    val store = SettingsStore(routes.app)
    return try {
        val networkAtStart = routes.activeNetwork ?: return null
        val site = routes.resolve(this) ?: return null
        // A dashboard exception for HTTP on any network cannot authorize a lookup.
        if (site.usesHttp && (!site.local || !HomeNetwork.trusted(network))) return null
        val session = Session.guarded(this, site) {
            if (routes.activeNetwork != networkAtStart || store.read()?.sameDelivery(this) != true)
                throw ConnectionFailure(Problem.NETWORK)
            routes.check(this, site)
        }
        withTimeoutOrNull(12_000) {
            session.checkRoute()
            // Use enrollment's network/url parser on a separate, authenticated HA socket.
            // No registration changes, subscription, or request to the suggested origin.
            val link = connect(session) { ViewProtocol(it).suggestedLink() }
            session.checkRoute()
            link?.takeUnless { it == internalOrigin || it == dashboard.origin && cloud }
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        currentCoroutineContext().ensureActive()
        if (failure is ConnectionFailure && failure.problem == Problem.SESSION) throw failure
        null
    }
}
