package com.smartqasa.view

import com.smartqasa.view.connection.Vault
import com.smartqasa.view.connection.forInternalAddress
import com.smartqasa.view.connection.verifiedInternal
import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.core.DisplayMode
import com.smartqasa.view.core.HomeNetwork
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Exercise the Android Keystore using synthetic credentials without saving a home or opening a socket. */
class LocalAddressTest {
    @Test fun switchingToLocalPreservesTheSessionRegistrationAndKioskChoices() {
        val external = checkNotNull(Dashboard.forSetup("https://demo.example.org/dash?area=hall#light"))
        val link = "https://fixture.ui.nabu.casa"
        val wifi = checkNotNull(HomeNetwork.wifi("Test home"))
        val saved = Configuration(external, DisplayMode(kiosk = true),
            Vault.seal("fixture-refresh", external.origin, link), wifi, link,
            Vault.seal("fixture-registration", "hook:" + external.origin, link),
            reports = false, commands = true, remoteUpdates = true, beta = true, overnight = true)
        val urls = JSONObject().put("external", external.origin).put("cloud", link)
            .put("internal", "http://192.168.4.22:8123")
        val candidate = checkNotNull(verifiedInternal(saved, urls, JSONObject(urls.toString())))
        val local = saved.forInternalAddress(candidate)
        assertEquals("fixture-refresh", Vault.open(checkNotNull(local.credential), candidate.origin, link))
        assertEquals("fixture-registration", Vault.open(checkNotNull(local.webhook), "hook:" + candidate.origin, link))
        assertEquals(candidate.url, local.route(wifi)?.url)
        assertEquals(link + external.path, local.route("wifi:Away")?.url)
        assertEquals(link, local.controlRoute(wifi)?.origin)
        assertTrue(local.display.kiosk && local.beta && local.overnight && local.remoteUpdates && local.commands)
        assertFalse(local.reports)
    }
}
