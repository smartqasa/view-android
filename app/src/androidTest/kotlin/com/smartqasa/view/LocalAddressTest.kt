package com.smartqasa.view

import com.smartqasa.view.connection.Vault
import com.smartqasa.view.connection.forInternalAddress
import com.smartqasa.view.connection.internalCandidate
import com.smartqasa.view.connection.openCredential
import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.core.DisplayMode
import com.smartqasa.view.core.HomeNetwork
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Exercise the Android Keystore using synthetic credentials without saving a home or opening a socket. */
class LocalAddressTest {
    @Test fun switchingToLocalPreservesTheSessionRegistrationAndKioskChoices() {
        val external = checkNotNull(Dashboard.forSetup("https://demo.example.org/portal?area=hall#light"))
        val link = "https://fixture.ui.nabu.casa"
        val wifi = checkNotNull(HomeNetwork.wifi("Test home"))
        val saved = Configuration(external, DisplayMode(kiosk = true),
            Vault.seal("fixture-refresh", external.origin, link), wifi, link,
            "fixture-registration",
            reports = false, commands = true, remoteUpdates = true, beta = true, overnight = true)
        val candidate = checkNotNull(saved.internalCandidate("http://192.168.4.22:8123"))
        val local = saved.forInternalAddress(candidate)
        assertEquals("fixture-refresh", local.openCredential())
        assertEquals("fixture-registration", local.installId)
        assertEquals(candidate.url, local.route(wifi)?.url)
        assertEquals(link + external.path, local.route("wifi:Away")?.url)
        assertEquals(link, local.controlRoute(wifi)?.origin)
        assertTrue(local.display.kiosk)
        assertEquals(Product.managed, local.beta)
        assertEquals(Product.managed, local.overnight)
        assertEquals(Product.managed, local.remoteUpdates)
        assertEquals(Product.kiosk, local.commands)
        assertFalse(local.reports)
        assertEquals(external.origin, local.dashboard.origin)
        val changed = local.copy(internalOrigin = "http://10.0.0.2")
        assertTrue(runCatching { changed.openCredential() }.isFailure)
        assertEquals(local.installId, changed.installId)
        val restored = local.forInternalAddress(null)
        assertEquals("fixture-refresh", restored.openCredential())
        assertEquals("fixture-registration", restored.installId)
        // Removing just the internal URL keeps the chosen external override on every network.
        assertEquals(link + external.path, restored.route(wifi)?.url)
        assertEquals(link + external.path, restored.route(null)?.url)
    }

    @Test fun oneHttpsOriginIsEnoughToAddAndReplaceTheInternalUrl() {
        val external = checkNotNull(Dashboard.forSetup("https://home.example.org/portal"))
        val home = Configuration(external, DisplayMode(), Vault.seal("session", external.origin, null),
            "wifi:Fixture", installId = "registration",
            shareLocation = true)
        val first = home.forInternalAddress(checkNotNull(home.internalCandidate("http://homeassistant.local:8123")))
        val updated = first.forInternalAddress(checkNotNull(first.internalCandidate("http://192.168.1.22")))
        assertEquals("session", updated.openCredential())
        assertEquals("registration", updated.installId)
        assertTrue(updated.shareLocation)
        assertEquals("http://192.168.1.22/portal", updated.route(home.network)?.url)
        assertEquals(external.url, updated.route(null)?.url)
        assertEquals(external.origin, updated.controlRoute(home.network)?.origin)
    }
}
