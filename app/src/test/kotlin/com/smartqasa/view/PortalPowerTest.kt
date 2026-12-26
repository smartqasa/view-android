package com.smartqasa.view

import android.webkit.ValueCallback
import android.webkit.WebView
import com.smartqasa.view.browser.PortalPower
import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.core.DisplayMode
import com.smartqasa.view.core.HomeNetwork
import com.smartqasa.view.kiosk.TabletBattery
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.*

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37])
class PortalPowerTest {
    private val site = checkNotNull(Dashboard.forSetup("https://home.example.org/lovelace"))
    private val wifi = checkNotNull(HomeNetwork.wifi("Test home"))

    @Test fun requiresAnAuthenticatedTabletAndTheApprovedRouteButNoRegistrationOrReports() {
        val saved = Configuration(site, DisplayMode(kiosk = true), "local", reports = false)
        val local = checkNotNull(Dashboard.forSetup("http://192.168.1.12:8123"))
        assertEquals(Product.kiosk, PortalPower.approved(saved, site, null))
        assertFalse(PortalPower.approved(saved.copy(credential = ""), site, null))
        assertFalse(PortalPower.approved(saved.copy(display = DisplayMode()), site, null))
        assertFalse(PortalPower.approved(saved, local, wifi))
        val lan = saved.copy(dashboard = local, network = wifi)
        assertEquals(Product.kiosk, PortalPower.approved(lan, local, wifi))
        assertFalse(PortalPower.approved(lan, local, null))
        assertFalse(PortalPower.approved(lan, local, HomeNetwork.wifi("Other")))
        assertFalse(PortalPower.approved(lan.copy(network = HomeNetwork.LESS_SECURE), local, wifi))
    }

    @Test fun exactPanelAndOriginAreRequiredOnEveryUpdate() {
        for (path in listOf("/smartqasa-portal", "/smartqasa-portal/", "/smartqasa-portal/kitchen?x=1#lights",
            "/smartqasa-portal?a/b", "/smartqasa-portal#clock"))
            assertTrue(PortalPower.onPortal(site, site.origin + path))
        for (path in listOf("/local/smartqasa-portal", "/smartqasa-portal-extra", "/?panel=smartqasa-portal",
            "/lovelace/smartqasa-portal", "/smartqasa-portal%2F", "/auth", "/SMARTQASA-PORTAL"))
            assertFalse(PortalPower.onPortal(site, site.origin + path))
        assertFalse(PortalPower.onPortal(site, "https://other.example.org/smartqasa-portal"))
        assertFalse(PortalPower.onPortal(site, "https://home.example.org:8443/smartqasa-portal"))
        assertFalse(PortalPower.onPortal(site, null))
    }

    @Test fun changesFollowTheCurrentPanelAndAreClearedOnceOnInvalidation() {
        val scripts = mutableListOf<String>()
        var address = site.origin + "/smartqasa-portal"
        val page = object : WebView(RuntimeEnvironment.getApplication()) {
            override fun getUrl() = address
            override fun evaluateJavascript(script: String, callback: ValueCallback<String>?) {
                scripts += script
            }
        }
        var allowed = true
        var reading: TabletBattery? = TabletBattery(65, false, false)
        val power = PortalPower(page, site, { reading }, { allowed && Product.kiosk })
        power.changed()
        assertTrue(scripts.isEmpty())
        power.panel(ready = true, present = false)
        if (!Product.kiosk) {
            assertTrue(scripts.isEmpty())
            return
        }
        assertTrue(scripts.single().endsWith(",65,false)"))
        power.panel(ready = true, present = true)
        power.changed()
        assertEquals(1, scripts.size)
        reading = TabletBattery(65, true, false)
        power.changed()
        assertTrue(scripts.last().endsWith(",65,true)"))
        reading = TabletBattery(null, false, null)
        power.changed()
        assertTrue(scripts.last().endsWith(",null,null)"))
        reading = TabletBattery(0, false, true)
        power.changed()
        assertTrue(scripts.last().endsWith(",0,false)"))
        address = site.origin + "/config"
        power.changed()
        assertTrue(scripts.last().endsWith(",null,null)"))
        address = site.origin + "/smartqasa-portal/home"
        power.panel(true, false)
        allowed = false
        power.changed()
        power.stop()
        power.changed()
        assertEquals(7, scripts.size)
        assertTrue(scripts.last().endsWith(",null,null)"))
        page.destroy()
    }
}
