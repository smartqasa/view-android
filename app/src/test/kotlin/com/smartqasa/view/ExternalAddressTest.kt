package com.smartqasa.view

import com.smartqasa.view.connection.externalOrigin
import com.smartqasa.view.connection.forLocalAddress
import com.smartqasa.view.connection.forRemoteAddress
import com.smartqasa.view.connection.localReplacement
import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.core.DisplayMode
import com.smartqasa.view.core.HomeNetwork
import com.smartqasa.view.core.linkOrigin
import com.smartqasa.view.mobile.LocationSharing
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37])
class ExternalAddressTest {
    private val lan = checkNotNull(Dashboard.forSetup("http://homeassistant.local:8123/portal?room=1#light"))
    private val home = checkNotNull(HomeNetwork.wifi("Home"))
    private val link = "https://fixture.ui.nabu.casa"
    private val custom = "https://home.example.org:8443"
    private val display = DisplayMode(kiosk = Product.kiosk, keepAwake = false, brightness = 42)
    private val device = Configuration(lan, display, "sealed", home, link, "registration",
        reports = true, localAccess = true, shareLocation = true, phoneSensors = setOf("phone_wifi_signal"))

    @Test fun explicitServerRequiresAnHttpsOriginAndCannotBroadenLinkDiscovery() {
        assertEquals(custom, externalOrigin(" HTTPS://Home.Example.ORG:8443/ "))
        assertEquals("https://example.org", externalOrigin("https://EXAMPLE.ORG:443"))
        assertNull(linkOrigin(custom))
        assertNull(externalOrigin(null))
        for (invalid in listOf("", "example.org", "//example.org", "http://homeassistant.local",
            "https://user@example.org", "https://example.org:65536", "https://account.nabucasa.com",
            "$custom/dashboard", "$custom//", "$custom?q=test", "$custom#fragment", "$custom?",
            "$custom/#", "https://example.org\\malformed", "https://host name.example")) {
            assertNull(externalOrigin(invalid), invalid)
            assertFailsWith<IllegalArgumentException>(invalid) { device.forRemoteAddress(invalid, false) }
        }
    }

    @Test fun routesSwitchTogetherOnCellularAndReturnToTrustedHome() {
        for (remote in listOf(link, custom)) {
            val saved = device.copy(remote = remote)
            for (network in listOf(home, null, "wifi:Guest", HomeNetwork.VPN, home)) {
                val active = if (network == home) lan.origin else remote
                assertEquals(active + lan.path, saved.route(network)?.url)
                assertEquals(active, saved.reportRoute(network)?.origin)
                assertEquals(active, saved.deliveryRoute(network)?.origin)
                assertEquals(remote, LocationSharing.destination(saved, network)?.origin)
            }
            assertEquals(remote, saved.copy(localAccess = false).deliveryRoute(home)?.origin)
            val unrestricted = saved.copy(network = HomeNetwork.LESS_SECURE)
            assertEquals(remote + lan.path, unrestricted.route(null)?.url)
            assertEquals(remote, unrestricted.deliveryRoute(null)?.origin)
            val unlinked = unrestricted.copy(remote = null)
            assertEquals(lan, unlinked.route(null))
            assertNull(unlinked.deliveryRoute(null))
            assertNull(LocationSharing.destination(unlinked, null))
        }
    }

    @Test fun manualLocalAddressIsValidatedWithoutConnectingOrChangingTheDashboardPath() {
        val replacement = "http://192.168.1.30:8123"
        assertFalse(device.canEditInternal)
        assertEquals(replacement + lan.path, device.localReplacement(" $replacement/ ")?.url)
        assertEquals(lan.url, device.localReplacement(lan.origin)?.url)
        assertEquals(replacement + lan.path, device.copy(network = null).localReplacement(replacement)?.url)
        assertNull(device.copy(installId = null).localReplacement(replacement))
        assertNull(device.copy(display = DisplayMode(kiosk = !Product.kiosk)).localReplacement(replacement))
        for (invalid in listOf(null, "", "192.168.1.30", "http://127.0.0.1", "http://public.example.org",
            "http://user@homeassistant.local", link, "$replacement/subpath", "$replacement?", "$replacement#")) {
            assertNull(device.localReplacement(invalid))
        }
        assertFailsWith<IllegalStateException> { device.forLocalAddress(checkNotNull(Dashboard.forSetup(replacement))) }
        val primary = checkNotNull(Dashboard.forSetup(custom + lan.path))
        val secure = Configuration(primary, display, "sealed", home, link, "registration")
        assertTrue(secure.canEditInternal)
        assertNull(secure.localReplacement(custom))
        assertEquals(lan.url, secure.localReplacement(lan.origin)?.url)
    }

    @Test fun editedLanNeverFallsBackToTheEnrollmentAddressOrInheritsHttpDelivery() {
        val replacement = "http://192.168.1.30:8123"
        val store = SettingsStore(RuntimeEnvironment.getApplication())
        store.save(device.copy(internalOrigin = replacement))
        val changed = checkNotNull(store.read())
        assertEquals(lan.origin, changed.dashboard.origin)
        assertEquals(replacement, changed.localHttp?.origin)
        assertEquals(device.installId, changed.installId)
        assertEquals(device.display, changed.display)
        assertFalse(changed.localAccess || device.sameDelivery(changed))
        assertFalse(changed.allowsDelivery(home, lan))
        assertFalse(changed.permitsAppTap(lan, home))
        for (current in listOf(home, null, "wifi:Other", home)) {
            val origin = if (current == home) replacement else link
            assertEquals(origin + lan.path, changed.route(current)?.url)
            assertEquals(origin + lan.path, changed.reportRoute(current)?.url)
            assertEquals(link, changed.deliveryRoute(current)?.origin)
            assertEquals(link, LocationSharing.destination(changed, current)?.origin)
        }
        val approved = changed.copy(localAccess = true)
        assertEquals(replacement, approved.deliveryRoute(home)?.origin)
        assertEquals(link, approved.copy(alwaysRemote = true).deliveryRoute(home)?.origin)
        assertEquals(link, approved.copy(alwaysRemote = true).route(home)?.origin)
        val localOnly = changed.copy(remote = null)
        assertEquals(replacement + lan.path, localOnly.route(home)?.url)
        assertNull(localOnly.deliveryRoute(home))
        assertNull(localOnly.route(null))
        assertNull(localOnly.route("wifi:Other"))
        val unrestricted = localOnly.copy(network = HomeNetwork.LESS_SECURE)
        assertEquals(replacement + lan.path, unrestricted.route(null)?.url)
        assertNull(unrestricted.reportRoute(null))
        assertNull(unrestricted.deliveryRoute(null))
        assertEquals(link, unrestricted.copy(remote = link).route(null)?.origin)
        assertNull(changed.copy(dashboard = checkNotNull(Dashboard.forSetup("http://10.0.0.12"))).internalOrigin)
    }

    @Test fun forcingExternalAlsoOverridesLocalDeliveryWithoutErasingTheLanGrant() {
        val always = device.forRemoteAddress(link, true)
        assertTrue(always.localAccess && always.alwaysRemote)
        assertFalse(device.sameDelivery(always))
        assertEquals(device.credential, always.credential)
        assertEquals(link + lan.path, always.route(home)?.url)
        assertEquals(link, always.deliveryRoute(home)?.origin)
        assertEquals(link, always.reportRoute(home)?.origin)
        assertFalse(always.allowsDelivery(home, lan))
        assertEquals(lan, always.forRemoteAddress(link, false).deliveryRoute(home))
        val primary = checkNotNull(Dashboard.forSetup("https://primary.example.org" + lan.path))
        val secure = Configuration(primary, display, "sealed", home, custom, "registration",
            internalOrigin = lan.origin, localAccess = true)
        assertEquals(lan.url, secure.route(home)?.url)
        assertEquals(custom + lan.path, secure.route(null)?.url)
        assertEquals(custom, secure.controlRoute(home)?.origin)
        assertEquals(custom + lan.path, secure.copy(alwaysRemote = true).route(home)?.url)
        assertEquals(custom, secure.copy(alwaysRemote = true).deliveryRoute(home)?.origin)
        assertEquals(primary.origin, secure.copy(remote = primary.origin, alwaysRemote = true).route(home)?.origin)
    }

    @Test fun alwaysRemoteAlsoKeepsAnApprovedManagedInstallerOnTheSelectedHttpsRoute() {
        val saved = device.copy(remote = custom).copy(manageApps = true)
        val remote = saved.forRemoteAddress(custom, true)
        if (Product.managed) {
            assertTrue(saved.localApps && remote.localApps)
            assertEquals(lan.origin, saved.appRoute(home)?.origin)
            assertEquals(custom, remote.appRoute(home)?.origin)
            assertEquals(custom, remote.appRoute(home, legacyServer = true)?.origin)
            assertEquals(custom, remote.deliveryRoute(home)?.origin)
            assertFalse(remote.allowsDelivery(home, lan))
            assertEquals(lan.origin, remote.forRemoteAddress(custom, false).appRoute(home)?.origin)
        } else {
            assertNull(saved.appRoute(home))
            assertNull(remote.appRoute(home))
        }
    }

    @Test fun httpsPrimaryUsesTheInternalUrlUnlessForcedExternalWithoutRebindingTheCredential() {
        val store = SettingsStore(RuntimeEnvironment.getApplication())
        for (origin in listOf(link, custom)) {
            val primary = checkNotNull(Dashboard.forSetup(origin + lan.path))
            val saved = Configuration(primary, display, "sealed", home, installId = "registration",
                internalOrigin = lan.origin, localAccess = true,
                previousExternal = if (origin == link) custom else null)
            val forced = saved.forRemoteAddress(origin, true)
            assertNull(forced.remote)
            assertEquals(saved.credential, forced.credential)
            assertFalse(saved.sameDelivery(forced))
            store.save(forced)
            val loaded = checkNotNull(store.read())
            assertTrue(loaded.alwaysRemote && loaded.localAccess)
            assertEquals(primary.url, loaded.route(home)?.url)
            assertEquals(primary.url, loaded.reportRoute(home)?.url)
            assertEquals(origin, loaded.deliveryRoute(home)?.origin)
            assertFalse(loaded.allowsDelivery(home, lan))
            val automatic = loaded.forRemoteAddress(null, false)
            assertTrue(saved.sameDelivery(automatic))
            assertEquals(lan.url, automatic.route(home)?.url)
            assertEquals(lan.origin, automatic.deliveryRoute(home)?.origin)
            assertEquals(primary.url, automatic.route(null)?.url)
            assertEquals(origin, automatic.deliveryRoute("wifi:Guest")?.origin)
            assertEquals(saved.previousExternal, automatic.previousExternal)
            assertNull(automatic.copy(installId = "other-registration").previousExternal)
        }
    }

    @Test fun storedChoiceIsSpecificToThisHomeAndInactiveTextNeverRoutes() {
        val store = SettingsStore(RuntimeEnvironment.getApplication())
        val manual = device.copy(remote = custom, alwaysRemote = true)
        store.save(manual)
        assertTrue(manual.sameDelivery(checkNotNull(store.read())))
        assertEquals(custom, store.read()?.route(home)?.origin)
        store.save(device.copy(previousExternal = custom))
        val linked = checkNotNull(store.read())
        assertEquals(custom, linked.previousExternal)
        assertEquals(link, linked.route(null)?.origin)
        assertEquals(lan.origin, linked.route(home)?.origin)
        assertEquals(device.phoneSensors, linked.phoneSensors)
        assertEquals(device.display, linked.display)
        assertEquals(device.installId, linked.installId)
        val other = linked.copy(dashboard = checkNotNull(Dashboard.forSetup("http://192.168.1.9")))
        assertNull(other.remote)
        assertNull(other.previousExternal)
        assertNull(other.route(null))
        assertNull(linked.copy(remote = null).previousExternal)
        store.revoke(checkNotNull(linked.installId))
        assertNull(store.read()?.previousExternal)
    }
}
