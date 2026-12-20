package com.smartqasa.view.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ConnectionTest {
    private val local = checkNotNull(Dashboard.forSetup("http://homeassistant.local:8123/dash?room=1#light"))
    private val remote = "https://example.ui.nabu.casa"

    @Test fun callbackHasExactOriginStateAndSingleUseCode() {
        val auth = Authorization(local)
        val state = auth.url.substringAfter("&state=")
        val ok = Authorization.RETURN + "?code=fixture&state=" + state
        listOf(ok.replace("github.com", "example.org"), ok + "&code=duplicate",
            ok + "&state=duplicate", ok + "#other", ok.replace(state, "wrong"), ok + "&error=denied",
            ok.replace("/auth-callback", "/auth-callback/other")
        ).forEach { assertNull(auth.consume(it)) }
        assertEquals("fixture", auth.consume(ok))
        assertNull(auth.consume(ok))
        assertNull(Authorization(local).consume(ok))
    }

    @Test fun trustRequiresAnExactNetworkAndOnlyValidatedLinkCanReceiveTheSession() {
        val wifi = HomeNetwork.wifi("Home")
        assertNull(HomeNetwork.wifi("<unknown ssid>"))
        assertNull(HomeNetwork.route(local, wifi, null, null))
        assertNull(HomeNetwork.route(local, wifi, "wifi:Other", null))
        assertEquals(local, HomeNetwork.route(local, wifi, wifi, remote))
        assertEquals(remote + local.path, HomeNetwork.route(local, wifi, HomeNetwork.VPN, remote)?.url)
        assertEquals(local, HomeNetwork.route(local, HomeNetwork.ETHERNET, HomeNetwork.ETHERNET, remote))
        assertEquals(local, HomeNetwork.route(local, HomeNetwork.ANY, null, null))
        for (bad in listOf("http://example.ui.nabu.casa", remote + ".other.org", remote + "/auth/token",
            "https://hooks.nabu.casa", "https://user@example.ui.nabu.casa", remote + ":8123")) {
            assertNull(HomeNetwork.route(local, wifi, null, bad))
        }
    }

    @Test fun dashboardPathsStayAtTheChosenOriginAndPreserveNavigation() {
        for (bad in listOf("//other.org", "/auth/authorize", "/api/webhook/id", "/?external_auth=0",
            "/?code=example", "https://other.org", "/#token=example")) assertNull(local.withPath(bad))
        assertEquals(local.origin + "/config", local.withPath("/config")?.url)
        assertEquals(local.origin + "/dash?room=1&external_auth=1#light", local.forFrontend())
        assertTrue(local.withPath("/")!!.forFrontend().endsWith("/?external_auth=1"))
    }

    @Test fun discoverNamedTlsEndpointWithoutFollowingItsPath() {
        val home = NearbyHome.fromService("Home", "10.0.2.2", 8123,
            "http://homeassistant.local:8123", "$remote/dash")
        assertEquals(remote, home?.address)
        assertNull(NearbyHome.fromService("Home", "10.0.2.2", 8123, null, "https://user@bad.invalid"))
    }
}
