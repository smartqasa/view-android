package com.smartqasa.view

import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.core.DisplayMode
import com.smartqasa.view.core.HomeNetwork
import kotlin.test.*

class AppConsentTest {
    private val secure = checkNotNull(Dashboard.forSetup("https://home.example.org"))
    private val lan = checkNotNull(Dashboard.forSetup("http://192.168.70.10"))
    private val wifi = HomeNetwork.WIFI + "fixture"
    private val home = Configuration(secure, DisplayMode(kiosk = true), credential = "session",
        network = wifi, installId = "first", internalOrigin = lan.origin, localAccess = true)

    @Test fun localLaunchRequiresTheSignedInSelectedHomeButNoReportingOrRemoteGrant() {
        val selected = Configuration(lan, DisplayMode(Product.kiosk), "login", wifi, reports = false)
        assertTrue(selected.permitsAppTap(lan, wifi))
        assertFalse(selected.permitsAppTap(lan, null))
        assertFalse(selected.permitsAppTap(lan, wifi + "2"))
        assertFalse(selected.copy(credential = null).permitsAppTap(lan, wifi))
        assertFalse(selected.copy(network = HomeNetwork.LESS_SECURE).permitsAppTap(lan, wifi))
        assertFalse(selected.permitsAppTap(secure, wifi))
        assertTrue(home.permitsAppTap(lan, wifi))
        assertFalse(home.permitsAppTap(secure, wifi))
        assertTrue(home.permitsAppTap(secure, null))
    }

    @Test fun deviceOwnerProductOnlyAndSeparateTrustedRoute() {
        assertFalse(home.manageApps)
        assertFalse(home.allowsDelivery(wifi, secure))
        val allowed = home.copy(manageApps = true)
        assertEquals(Product.managed, allowed.manageApps)
        assertEquals(Product.managed, allowed.allowsDelivery(wifi, secure))
        assertEquals(lan.origin, allowed.route(wifi)?.origin)
        assertEquals(lan.origin, allowed.deliveryRoute(wifi)?.origin)
        assertEquals(secure.origin, allowed.controlRoute(wifi)?.origin)
        assertFalse(allowed.reports || allowed.remoteUpdates || allowed.overnight || allowed.commands)
        assertFalse(allowed.allowsDelivery(wifi, checkNotNull(Dashboard.forSetup("https://other.example.org"))))
        assertFalse(Configuration(lan, DisplayMode(true), "login", wifi, installId = "home",
            localAccess = true, manageApps = true).manageApps)
    }

    @Test fun cannotMoveConsentOrRestoreAnOldGrant() {
        val allowed = home.copy(manageApps = true)
        for (changed in listOf(allowed.copy(installId = null), allowed.copy(installId = "other"),
            allowed.copy(network = null), allowed.copy(credential = "new"), allowed.copy(internalOrigin = null),
            allowed.copy(display = DisplayMode()), allowed.copy(dashboard = lan), allowed.copy(manageApps = false))) {
            assertFalse(changed.manageApps)
            assertFalse(changed.copy(display = DisplayMode(true), credential = "session",
                installId = "first", network = wifi, internalOrigin = lan.origin, dashboard = secure).manageApps)
        }
        assertEquals(!Product.managed, home.sameDelivery(allowed))
    }

    @Test fun localAccessAndManagementMustEachBeGrantedOnTheSameRegistration() {
        val selected = Configuration(lan, DisplayMode(kiosk = true), "token", network = wifi, installId = "id")
        assertFalse(selected.copy(manageApps = true).manageApps)
        val trusted = selected.copy(localAccess = true)
        assertNull(trusted.appRoute(wifi))
        val granted = trusted.copy(manageApps = true)
        assertEquals(Product.managed, granted.localApps)
        assertEquals(Product.managed, granted.manageApps)
        assertEquals(if (Product.managed) lan.origin else null, granted.appRoute(wifi)?.origin)
        assertNull(granted.appRoute(wifi, legacyServer = true))
        assertFalse(granted.reports || granted.shareLocation || granted.controlsEnabled)
        assertNull(granted.appRoute(null))
        assertNull(granted.appRoute(wifi + "Guest"))
        for (revoked in listOf(granted.copy(credential = "changed"), granted.copy(installId = "new"),
            granted.copy(localAccess = false), granted.copy(network = HomeNetwork.LESS_SECURE),
            granted.copy(network = null), granted.copy(dashboard = secure), granted.copy(manageApps = false))) {
            assertFalse(revoked.localApps || revoked.manageApps)
            assertNull(revoked.appRoute(wifi))
            assertFalse(revoked.copy(localAccess = true).localApps)
        }
    }

    @Test fun olderHttpsOnlyGrantNeverAuthorizesLanOnItsOwn() {
        val legacy = Configuration(secure, DisplayMode(kiosk = true), "token", network = wifi, installId = "id",
            internalOrigin = lan.origin, localAccess = true, manageApps = true)
        assertFalse(legacy.localApps)
        assertEquals(if (Product.managed) secure.origin else null, legacy.appRoute(wifi)?.origin)
        assertFalse(legacy.copy(localAccess = false).copy(localAccess = true).localApps)
        val granted = legacy.copy(manageApps = false).copy(manageApps = true)
        assertEquals(if (Product.managed) lan.origin else null, granted.appRoute(wifi)?.origin)
        assertEquals(if (Product.managed) secure.origin else null, granted.appRoute(wifi, legacyServer = true)?.origin)
        assertEquals(if (Product.managed) secure.origin else null, granted.appRoute(null)?.origin)
        assertEquals(if (Product.managed) secure.origin else null, granted.copy(localAccess = false).appRoute(wifi)?.origin)
        assertFalse(granted.copy(localAccess = false).copy(localAccess = true).localApps)
        assertEquals(!Product.managed, legacy.sameDelivery(granted))
        assertEquals(secure.origin, granted.controlRoute(wifi)?.origin) // Location retains the existing secure route.
    }
}
