package com.smartqasa.view

import com.smartqasa.view.connection.Vault
import com.smartqasa.view.connection.forLocalAddress
import com.smartqasa.view.connection.forRemoteAddress
import com.smartqasa.view.connection.localReplacement
import com.smartqasa.view.connection.openCredential
import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.core.DisplayMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Android Keystore binding only. No saved home, network access or real account. */
class ExternalCredentialTest {
    @Test fun cloudPrimaryRemembersTheManualAddressWithoutUsingItUntilSelectedAgain() {
        val site = checkNotNull(Dashboard.forSetup("https://fixture.ui.nabu.casa/portal?room=1#light"))
        val lan = "http://192.168.1.21:8123"
        val manual = "https://external.example.org:8443"
        val home = Configuration(site, DisplayMode(kiosk = Product.kiosk),
            Vault.seal("fixture", site.origin, null, lan), "wifi:Home",
            installId = "fixture-registration", internalOrigin = lan, localAccess = true)
        val manualHome = home.forRemoteAddress(manual, false)
        val cloud = manualHome.forRemoteAddress(null, false)
        val forced = cloud.forRemoteAddress(site.origin, true)
        val automatic = forced.forRemoteAddress(site.origin, false)
        for (choice in listOf(cloud, forced, automatic)) {
            assertNull(choice.remote)
            assertEquals(manual, choice.previousExternal)
            assertEquals(site.url, choice.route(null)?.url)
            assertEquals(cloud.credential, choice.credential)
            assertTrue(runCatching { choice.copy(remote = manual).openCredential() }.isFailure)
        }
        assertEquals(site.url, forced.route(home.network)?.url)
        assertEquals(lan + site.path, automatic.route(home.network)?.url)
        val restored = automatic.forRemoteAddress(automatic.previousExternal, false)
        assertEquals(manual + site.path, restored.route(null)?.url)
        assertNull(restored.previousExternal)
        for (choice in listOf(manualHome, cloud, forced, automatic, restored)) {
            assertEquals("fixture", choice.openCredential())
            assertEquals(home.installId, choice.installId)
            assertEquals(lan, choice.internalOrigin)
            assertTrue(choice.localAccess)
        }
    }

    @Test fun changingTheHomeIpBindsTheNewOriginWithoutTransferringLocalAccess() {
        val site = checkNotNull(Dashboard.forSetup("http://192.168.1.10:8123/portal?room=1#switch"))
        val remote = "https://fixture.ui.nabu.casa"
        val home = Configuration(site, DisplayMode(kiosk = Product.kiosk, brightness = 48),
            Vault.seal("fixture", site.origin, remote),
            "wifi:Home", remote, "fixture-registration", reports = true, shareLocation = true,
            beta = Product.managed, overnight = Product.managed, remoteUpdates = Product.managed,
            phoneSensors = setOf("phone_power_save"), localAccess = true)
        val candidate = checkNotNull(home.localReplacement("http://192.168.1.21:8123"))
        val moved = home.forLocalAddress(candidate)
        assertEquals(candidate.url, moved.route(home.network)?.url)
        assertEquals(remote + site.path, moved.route(null)?.url)
        assertEquals(remote, moved.deliveryRoute(home.network)?.origin)
        assertTrue(runCatching { moved.copy(internalOrigin = null).openCredential() }.isFailure)
        assertTrue(runCatching { home.copy(internalOrigin = candidate.origin).openCredential() }.isFailure)
        val approved = moved.copy(localAccess = true)
        assertTrue(approved.forLocalAddress(candidate) === approved)
        val edited = approved.forRemoteAddress("https://external.example.org:8443", false)
        assertEquals(candidate.origin, edited.deliveryRoute(home.network)?.origin)
        val restored = edited.forLocalAddress(checkNotNull(edited.localReplacement(site.origin)))
        assertNull(restored.internalOrigin)
        assertEquals(site.url, restored.route(home.network)?.url)
        assertFalse(moved.localAccess || restored.localAccess)
        for (changed in listOf(moved, edited, restored)) {
            assertEquals("fixture", changed.openCredential())
            assertEquals(home.installId, changed.installId)
            assertEquals(home.display, changed.display)
            assertEquals(Product.managed, changed.beta && changed.overnight && changed.remoteUpdates)
            assertEquals(site.origin, changed.dashboard.origin)
            assertEquals(home.phoneSensors, changed.phoneSensors)
            assertTrue(changed.reports && changed.shareLocation)
        }
    }

    @Test fun customCloudRespectsTheLanAndPreservesTheManualOverride() {
        val site = checkNotNull(Dashboard.forSetup("http://homeassistant.local:8123/portal"))
        val manual = "https://external.example.org:8443"
        val alias = "https://house.example.org"
        val home = Configuration(site, DisplayMode(kiosk = Product.kiosk), Vault.seal("fixture", site.origin, null),
            "wifi:Home", installId = "fixture-registration", reports = true, localAccess = true)
        val linked = home.forRemoteAddress(manual, false).forRemoteAddress(alias, false, cloud = true)
        assertTrue(linked.cloud)
        assertEquals(manual, linked.previousExternal)
        assertEquals(site.url, linked.route(home.network)?.url)
        assertEquals("$alias/portal", linked.route(null)?.url)
        assertEquals("fixture", linked.openCredential())
        val restored = linked.forRemoteAddress(linked.previousExternal, false)
        assertFalse(restored.cloud)
        assertEquals(manual, restored.route(null)?.origin)
        assertEquals("fixture", restored.openCredential())
        assertEquals(home.installId, restored.installId)
        assertTrue(restored.localAccess)
    }

    @Test fun switchingBetweenManualAndLinkRebindsOnlyTheApprovedOrigins() {
        val site = checkNotNull(Dashboard.forSetup("http://homeassistant.local:8123/portal"))
        val manual = "https://external.example.org:8443"
        val link = "https://fixture.ui.nabu.casa"
        val home = Configuration(site, DisplayMode(kiosk = Product.kiosk), Vault.seal("fixture", site.origin, null),
            "wifi:Home", installId = "fixture-registration", reports = true, shareLocation = true,
            phoneSensors = setOf("phone_power_save"), localAccess = true)
        val external = home.forRemoteAddress(manual, false)
        val linked = external.forRemoteAddress(link, true)
        val restored = linked.forRemoteAddress(linked.previousExternal, false)
        val removed = linked.forRemoteAddress(null, false)
        for (changed in listOf(external, linked, restored, removed)) {
            assertEquals("fixture", changed.openCredential())
            assertEquals(home.installId, changed.installId)
            assertEquals(home.dashboard.origin, changed.dashboard.origin)
            assertEquals(home.phoneSensors, changed.phoneSensors)
            assertTrue(changed.localAccess && changed.reports && changed.shareLocation)
            assertTrue(runCatching { changed.copy(remote = "https://other.example.org").openCredential() }.isFailure)
        }
        assertEquals(manual, linked.previousExternal)
        assertEquals(link, linked.deliveryRoute(home.network)?.origin)
        assertEquals(manual, restored.route(null)?.origin)
        assertNull(removed.route(null))
        assertFalse(removed.alwaysRemote)
        assertNull(removed.previousExternal)
        assertTrue(runCatching { linked.copy(remote = manual).openCredential() }.isFailure)
    }
}
