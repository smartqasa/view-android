package com.smartqasa.view.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ConnectionTest {
    private val local = checkNotNull(Dashboard.forSetup("http://homeassistant.local:8123/portal?room=1#light"))
    private val remote = "https://example.ui.nabu.casa"

    @Test fun signInIdentifiesViewByTheSmartQasaWebsiteOnBothRoutes() {
        for (home in listOf(local, checkNotNull(Dashboard.forSetup(remote)))) {
            val url = Authorization(home).url
            assertEquals(home.origin + "/auth/authorize?response_type=code" +
                "&client_id=https%3A%2F%2Fwww.smartqasa.com" +
                "&redirect_uri=https%3A%2F%2Fwww.smartqasa.com%2Fauth-callback", url.substringBefore("&state="))
        }
    }

    @Test fun callbackHasExactOriginStateAndSingleUseCode() {
        val auth = Authorization(local)
        val state = auth.url.substringAfter("&state=")
        val ok = Authorization.RETURN + "?code=fixture&state=" + state
        listOf(ok.replace(Authorization.CLIENT, "https://example.org"),
            ok.replace(Authorization.CLIENT, "https://github.com/smartqasa/view-android"),
            ok + "&code=duplicate",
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
        val wired = HomeNetwork.wired("192.168.1.0/24", "192.168.1.1")
        assertEquals(local, HomeNetwork.route(local, wired, wired, remote))
        assertNull(HomeNetwork.route(local, "any", null, null))
        for (bad in listOf("http://example.ui.nabu.casa", remote + ".other.org", remote + "/auth/token",
            "https://hooks.nabu.casa", "https://user@example.ui.nabu.casa", remote + ":8123")) {
            assertNull(HomeNetwork.route(local, wifi, null, bad))
        }
    }

    @Test fun missingOrObsoleteChoicesNeverAuthorizeHttpEvenWithMatchingStrings() {
        for (unsafe in listOf(null, "any", "invalid", "wifi:", "wifi:<unknown ssid>")) {
            assertNull(HomeNetwork.route(local, unsafe, unsafe, null))
            assertEquals(remote + local.path, HomeNetwork.route(local, unsafe, unsafe, remote)?.url)
        }
        val tls = checkNotNull(Dashboard.forSetup("https://home.example.org/dashboard"))
        assertEquals(tls, HomeNetwork.route(tls, null, null, null))
        assertEquals(tls, HomeNetwork.route(tls, HomeNetwork.VPN, HomeNetwork.VPN, remote))
    }

    @Test fun explicitlyChosenTransportCanServeAsHome() {
        for (network in listOf(HomeNetwork.VPN, HomeNetwork.ETHERNET)) {
            assertEquals(local, HomeNetwork.route(local, network, network, remote))
            assertNull(HomeNetwork.route(local, network, null, null))
            assertEquals(remote + local.path, HomeNetwork.route(local, network, "wifi:Home", remote)?.url)
        }
    }

    @Test fun lessSecureAllowsOnlyTheConfiguredLocalHttpAddressWithoutANetworkCheck() {
        for (network in listOf(null, "wifi:Cafe", HomeNetwork.VPN, HomeNetwork.ETHERNET)) {
            assertEquals(local, HomeNetwork.route(local, HomeNetwork.LESS_SECURE, network, null))
            assertEquals(local, HomeNetwork.route(local, HomeNetwork.LESS_SECURE, network, remote))
        }
        assertNull(Dashboard.forSetup("http://server.example.org:8123"))
        assertTrue(!HomeNetwork.trusted(HomeNetwork.LESS_SECURE))
        assertTrue(HomeNetwork.hasSecurityChoice(HomeNetwork.LESS_SECURE))
    }

    @Test fun returningToTheSameWiredLanRestoresLocalAndOtherNetworksRequireApprovedHttps() {
        val home = HomeNetwork.wired("192.168.4.0/24", "192.168.4.1")
        for (other in listOf(HomeNetwork.wired("192.168.5.0/24", "192.168.5.1"),
            HomeNetwork.wired("192.168.4.0/24", "192.168.4.254"), null, HomeNetwork.wifi("Home"))) {
            assertNull(HomeNetwork.route(local, home, other, null))
            assertEquals(remote + local.path, HomeNetwork.route(local, home, other, remote)?.url)
        }
        assertEquals(local, HomeNetwork.route(local, home, home, remote))
    }

    @Test fun dashboardPathsStayAtTheChosenOriginAndPreserveNavigation() {
        for (bad in listOf("//other.org", "/auth/authorize", "/api/webhook/id", "/?external_auth=0",
            "/?code=example", "https://other.org", "/#token=example")) assertNull(local.withPath(bad))
        assertEquals(local.origin + "/config", local.withPath("/config")?.url)
        assertEquals(local.origin + "/portal?room=1&external_auth=1#light", local.forFrontend())
        assertTrue(local.withPath("/")!!.forFrontend().endsWith("/?external_auth=1"))
    }

    @Test fun discoverNamedTlsEndpointWithoutFollowingItsPath() {
        val home = NearbyHome.fromService("Home", "10.0.2.2", 8123,
            "http://homeassistant.local:8123", "$remote/portal")
        assertEquals(remote, home?.address)
        assertNull(NearbyHome.fromService("Home", "10.0.2.2", 8123, null, "https://user@bad.invalid"))
    }
}
