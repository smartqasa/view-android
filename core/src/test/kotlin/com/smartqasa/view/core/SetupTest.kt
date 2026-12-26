package com.smartqasa.view.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SetupTest {
    @Test fun acceptsRemoteAddressesAndDefaultsToHttps() {
        val site = assertNotNull(Dashboard.forSetup(" example.ui.nabu.casa/portal "))
        assertEquals("https://example.ui.nabu.casa/portal", site.url)
        assertFalse(site.local)
        assertTrue(assertNotNull(Dashboard.forSetup("https://ha.local")).local)
        assertNull(Dashboard.forSetup("https://account.nabucasa.com/"))
    }

    @Test fun doesNotSaveLoginCallbacksOrEmbeddedPasswords() {
        listOf("", "not an address", "/dashboard", "https://user:pass@example.org",
            "https://example.org/auth/authorize", "https://example.org/?code=example",
            "https://example.org/#access_token=example", "https://example.org/?%74oken=example"
        ).forEach { assertNull(Dashboard.forSetup(it), it) }
        assertNotNull(Dashboard.parse("https://example.org/auth/authorize?code=example"))
    }

    @Test fun nearbyUsesResolvedAddressAndDiscardsAdvertisedPathsAndFormatControls() {
        val home = assertNotNull(NearbyHome.fromService("Test\u202e home", "10.0.2.2", 8123,
            "http://example.local:8123/untrusted"))
        assertEquals("Test home", home.name)
        assertEquals("http://10.0.2.2:8123", home.address)
    }

    @Test fun nearbyIgnoresUnsafeCandidatesAndNeverDowngradesTls() {
        for (host in listOf("127.0.0.1", "203.0.113.1", "other.local", "10.0.2.2/other")) {
            assertNull(NearbyHome.fromService("Home", host, 8123, null))
        }
        assertNull(NearbyHome.fromService("Home", "10.0.2.2", 0, null))
        assertEquals("https://home.example.org", NearbyHome.fromService("Home", "10.0.2.2", 8123,
            "https://home.example.org")?.address)
        assertEquals("https://10.0.2.2:8123", NearbyHome.fromService(
            "Home", "10.0.2.2", 8123, "https://10.0.2.2:8123"
        )?.address)
    }
}
