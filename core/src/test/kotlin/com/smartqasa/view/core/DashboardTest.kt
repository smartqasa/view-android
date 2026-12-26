package com.smartqasa.view.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DashboardTest {
    private val site = checkNotNull(Dashboard.parse("https://ha.example.org/portal"))

    @Test fun keepsTheConfiguredDashboardRoute() {
        val dashboard = assertNotNull(Dashboard.parse(" HTTPS://HA.Example.org:443/a%20b?mode=1#room "))
        assertEquals("https://ha.example.org/a%20b?mode=1#room", dashboard.url)
        assertEquals("https://ha.example.org", dashboard.origin)
        assertFalse(dashboard.usesHttp)
        assertEquals("https://ha.example.org/", Dashboard.parse("https://ha.example.org")?.url)
    }

    @Test fun recognizesLocalCleartextAddresses() {
        for (host in listOf("ha.local", "localhost", "[::1]", "127.0.0.1", "10.0.2.2",
            "172.16.0.1", "172.31.255.254", "192.168.1.1")) {
            assertTrue(assertNotNull(Dashboard.parse("http://$host:8123"), host).usesHttp)
        }
    }

    @Test fun refusesPublicOrAmbiguousHttp() {
        for (host in listOf("example.org", "ha.local.example.org", "172.15.0.1", "172.32.0.1",
            "192.169.1.1", "10.0.0.256", "10.0.0", "012.0.0.1", "0x7f000001", "2130706433")) {
            assertNull(Dashboard.parse("http://$host/"), host)
        }
    }

    @Test fun rejectsCredentialsAndAmbiguousAuthorities() {
        listOf("", "ha.example.org", "/portal", "//ha.example.org", "https:///portal",
            "https://user:pass@ha.example.org", "https://@ha.example.org",
            "https://bad.example\\@ha.example.org", "https://ha.example.org%2f.other.org",
            "https://ha.example.org:", "https://ha.example.org:0", "https://ha.example.org:65536",
            "https://ha.example.org:0443", "https://ha.example.org/\nlogin", "https://ha.example.org/a b"
        ).forEach { assertNull(Dashboard.parse(it), it) }
    }

    @Test fun sameOriginIncludesLoginAndAdminRoutesInBothModes() {
        for (path in listOf("/auth/authorize?redirect_uri=%2Fportal", "/config", "/portal#kitchen")) {
            for (kiosk in listOf(true, false)) {
                assertEquals(Navigation.IN_VIEW, site.navigate("https://HA.example.org:443$path", kiosk, false))
            }
        }
    }

    @Test fun onlyUserInitiatedExternalHttpsCanPromptOnPhone() {
        for (link in listOf("https://ha.example.org.evil.example", "https://ha.example.org:8123",
            "https://other.example.org/")) {
            assertEquals(Navigation.ASK_BROWSER, site.navigate(link, kiosk = false, userGesture = true))
            assertEquals(Navigation.BLOCK, site.navigate(link, kiosk = true, userGesture = true))
            assertEquals(Navigation.BLOCK, site.navigate(link, kiosk = false, userGesture = false))
        }
    }

    @Test fun neverLaunchesAnExternalIntentForOtherSchemes() {
        listOf("file:///data", "content://a/b", "javascript:alert(1)", "data:text/html,hi",
            "intent://scan", "http://ha.local", "http://ha.example.org", "tel:123"
        ).forEach { assertEquals(Navigation.BLOCK, site.navigate(it, false, true), it) }
    }

    @Test fun localHttpNeverSharesItsOriginWithHttpsOrAnotherPort() {
        val local = assertNotNull(Dashboard.parse("http://ha.local:8123"))
        assertEquals(Navigation.IN_VIEW, local.navigate("http://ha.local:8123/config", true, false))
        assertEquals(Navigation.BLOCK, local.navigate("https://ha.local:8123/", true, false))
        assertEquals(Navigation.BLOCK, local.navigate("http://ha.local/", true, false))
    }

    @Test fun displayOverridesStopWhenLeavingKiosk() {
        val mode = DisplayMode(kiosk = true, brightness = 45)
        assertTrue(mode.preventSleep)
        assertEquals(0.45f, mode.windowBrightness)
        assertFalse(mode.copy(keepAwake = false).preventSleep)
        assertNull(mode.copy(brightness = 0).windowBrightness)
        assertNull(mode.copy(brightness = 101).windowBrightness)
        val phone = mode.copy(kiosk = false)
        assertFalse(phone.preventSleep)
        assertNull(phone.windowBrightness)
    }
}
