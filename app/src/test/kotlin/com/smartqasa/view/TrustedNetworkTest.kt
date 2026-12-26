package com.smartqasa.view

import android.Manifest
import android.content.DialogInterface
import android.net.ConnectivityManager
import android.net.IpPrefix
import android.net.LinkProperties
import android.net.NetworkCapabilities
import android.net.RouteInfo
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.widget.EditText
import android.widget.RadioButton
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.ViewModelProvider
import com.smartqasa.view.browser.Problem
import com.smartqasa.view.connection.ConnectionFailure
import com.smartqasa.view.connection.Grant
import com.smartqasa.view.connection.HomeAssistant
import com.smartqasa.view.connection.HomeRoutes
import com.smartqasa.view.connection.HttpSecurity
import com.smartqasa.view.connection.LoginRoute
import com.smartqasa.view.connection.Registration
import com.smartqasa.view.connection.SetupState
import com.smartqasa.view.connection.Step
import com.smartqasa.view.connection.internalAddress
import com.smartqasa.view.core.Authorization
import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.core.DisplayMode
import com.smartqasa.view.core.HomeNetwork
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowNetworkCapabilities
import org.robolectric.shadows.ShadowWifiInfo
import java.net.InetAddress
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37])
class TrustedNetworkTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val store get() = SettingsStore(app)
    private val manager get() = app.getSystemService(ConnectivityManager::class.java)
    private val local = checkNotNull(Dashboard.forSetup("http://homeassistant.local:8123/portal?area=1#light"))
    private val link = "https://fixture.ui.nabu.casa"
    private val home = checkNotNull(HomeNetwork.wifi("Home"))
    private val external = checkNotNull(Dashboard.forSetup("https://example.org/portal?area=1#light"))
    private fun registeredHome(kiosk: Boolean = false) = Configuration(external, DisplayMode(kiosk = kiosk),
        "sealed", home, installId = "sealed-hook")
    private fun launch() = Robolectric.buildActivity(MainActivity::class.java).setup().get()
    private fun MainActivity.tap(id: Int) { findViewById<View>(id).performClick() }
    private fun MainActivity.web(id: Int = R.id.browser) = findViewById<ViewGroup>(id)?.getChildAt(0) as? WebView
    private val MainActivity.draft get() = ViewModelProvider(this)[SetupState::class.java]

    private fun wifi(ssid: String, notify: Boolean = true, vpn: Boolean = false) {
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_LOCAL_NETWORK, Manifest.permission.ACCESS_FINE_LOCATION)
        val info = ShadowWifiInfo.newInstance()
        shadowOf(info).setSSID(ssid)
        shadowOf(app.getSystemService(WifiManager::class.java)).setConnectionInfo(info)
        val caps = ShadowNetworkCapabilities.newInstance()
        shadowOf(caps).addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
        if (vpn) shadowOf(caps).addTransportType(NetworkCapabilities.TRANSPORT_VPN)
        val active = checkNotNull(manager.activeNetwork)
        shadowOf(manager).setNetworkCapabilities(active, caps)
        if (notify) shadowOf(manager).networkCallbacks.toList().forEach { it.onCapabilitiesChanged(active, caps) }
    }

    @Test fun existingKioskCanChooseWifiFromRemoteAdministrationThenApproveEachFeature() {
        wifi("Home")
        store.save(Configuration(local, DisplayMode(kiosk = true), "sealed", HomeNetwork.LESS_SECURE,
            installId = "sealed-hook"))
        val screen = launch()
        screen.unlockSettings()
        chooseSetting(R.id.openSettings)
        if (!Product.kiosk) {
            assertNull(settingsPage().findViewById<android.view.View>(R.id.remoteSettings))
            return
        }
        chooseSetting(R.id.remoteSettings, R.id.localNetwork)
        screen.tap(R.id.mostSecure)
        screen.tap(R.id.next)
        screen.tap(R.id.homeWifi)
        assertEquals(home, store.read()?.network)
        assertFalse(checkNotNull(store.read()).localAccess)
        fun answer(button: Int) {
            val prompt = ShadowDialog.getLatestDialog() as AlertDialog
            prompt.getButton(button).performClick()
            shadowOf(Looper.getMainLooper()).idle()
        }
        val page = settingsPage()
        fun tapRow(id: Int) = checkNotNull(page.findViewById<View>(id)).performClick()
        tapRow(R.id.remoteDisplay)
        answer(DialogInterface.BUTTON_NEGATIVE)
        assertFalse(checkNotNull(store.read()).localAccess)
        tapRow(R.id.remoteDisplay)
        answer(DialogInterface.BUTTON_POSITIVE)
        assertTrue(checkNotNull(store.read()).localAccess)
        assertFalse(checkNotNull(store.read()).controlsEnabled)
        answer(DialogInterface.BUTTON_POSITIVE)
        val approved = checkNotNull(store.read())
        assertTrue(approved.remoteDisplay && approved.controlsEnabled)
        assertFalse(approved.commands || approved.remoteAudio || approved.remoteUpdates || approved.shareLocation)
        tapRow(R.id.localAccess)
        answer(DialogInterface.BUTTON_POSITIVE)
        assertFalse(checkNotNull(store.read()).controlsEnabled)
    }

    @Test fun lookupUsesOnlyTheSignedInServerAndDoesNotMoveTheSessionBeforeConfirmation() {
        wifi("Home")
        val saved = registeredHome()
        var network: String? = home
        val routes = HomeRoutes(app, launch().lifecycle) { network }
        val urls = JSONObject().put("internal", "http://192.168.4.22:8123")
        val visited = mutableListOf<String>()
        val candidate = runBlocking {
            saved.internalAddress(routes) { session ->
                session.checkRoute()
                visited.add(session.site.origin)
                urls
            }
        }
        assertEquals(listOf(external.origin), visited)
        assertEquals("http://192.168.4.22:8123/portal?area=1#light", candidate.url)
        assertNull(store.read())
        assertEquals(external, saved.dashboard)
        val linked = Configuration(external, DisplayMode(), "sealed", home, link, "hook",
            internalOrigin = local.origin)
        runBlocking {
            val next = linked.internalAddress(routes) { session ->
                assertEquals(link, session.site.origin)
                JSONObject().put("internal", "http://10.0.0.4").put("external", "https://elsewhere.example")
            }
            assertEquals("http://10.0.0.4", next.origin)
            assertEquals(link, linked.route(null)?.origin)
            val override = "https://new.example.org:8443"
            linked.copy(remote = override).internalAddress(routes) {
                assertEquals(override, it.site.origin)
                urls
            }
            val cloudLogin = Configuration(checkNotNull(Dashboard.forSetup(link)), DisplayMode(),
                "sealed", home, installId = "hook")
            assertEquals(local.origin, cloudLogin.internalAddress(routes) {
                assertEquals(link, it.site.origin)
                JSONObject().put("internal", local.origin)
            }.origin)
        }
        val missing = assertFailsWith<ConnectionFailure> {
            runBlocking { saved.internalAddress(routes) { JSONObject().put("internal", JSONObject.NULL) } }
        }
        assertEquals(Problem.LOCAL_ADDRESS, missing.problem)
        visited.clear()
        val changed = assertFailsWith<ConnectionFailure> {
            runBlocking {
                saved.internalAddress(routes) { session ->
                    visited.add(session.site.origin)
                    network = "wifi:Other"
                    urls
                }
            }
        }
        assertEquals(Problem.NETWORK, changed.problem)
        assertEquals(listOf(external.origin), visited)
        assertFailsWith<ConnectionFailure> {
            runBlocking { saved.internalAddress(routes) { error("Unexpected lookup away from home") } }
        }
    }

    @Test fun singleHttpsLoginCanSelectNetworkAndEnterInternalUrlInTheSameVisit() {
        wifi("Home")
        store.save(registeredHome(kiosk = Product.kiosk).copy(network = null))
        val screen = launch()
        if (Product.kiosk) screen.unlockSettings() else screen.openPhoneDrawer()
        chooseSetting(R.id.openSettings, R.id.dashboardSettings, R.id.editInternal)
        assertEquals(Step.INTERNAL, screen.draft.step)
        val field = screen.findViewById<EditText>(R.id.internalUrl)
        field.setText("http://public.example.org")
        screen.tap(R.id.saveAddress)
        assertEquals(Step.INTERNAL, screen.draft.step)
        field.setText(local.origin)
        screen.tap(R.id.saveAddress)
        assertEquals(Step.NETWORK, screen.draft.step)
        assertEquals("Home", screen.findViewById<EditText>(R.id.wifiName).text.toString())
        screen.tap(R.id.homeWifi)
        assertEquals(Step.INTERNAL, screen.draft.step)
        assertNotNull(screen.findViewById<View>(R.id.internalAddress))
        assertEquals(local.origin, screen.findViewById<EditText>(R.id.internalUrl).text.toString())
        screen.tap(R.id.back)
        assertNull(store.read()?.network)
        assertNull(store.read()?.internalOrigin)
    }

    @Test fun phoneLookupNeedsConfirmationAndRequestsNearbyAccessOnlyAfterApproval() {
        wifi("Home")
        shadowOf(app).denyPermissions(Manifest.permission.ACCESS_LOCAL_NETWORK)
        store.save(registeredHome(kiosk = Product.kiosk))
        val screen = launch()
        if (Product.kiosk) screen.unlockSettings() else screen.openPhoneDrawer()
        chooseSetting(R.id.openSettings, R.id.dashboardSettings, R.id.editInternal)
        assertNotNull(screen.findViewById<View>(R.id.internalAddress))
        val candidate = checkNotNull(Dashboard.forSetup("http://192.168.4.22:8123/portal?area=1#light"))
        screen.draft.localCandidate = candidate
        screen.draft.go(Step.CONFIRM_LOCAL)
        assertNull(shadowOf(screen).lastRequestedPermission)
        screen.tap(R.id.back)
        assertEquals(Step.INTERNAL, screen.draft.step)
        assertNull(screen.draft.localCandidate)
        assertEquals(external.url, store.read()?.dashboard?.url)
        screen.draft.localCandidate = candidate
        screen.draft.go(Step.CONFIRM_LOCAL)
        screen.tap(R.id.acceptInternal)
        assertTrue(Manifest.permission.ACCESS_LOCAL_NETWORK in
            shadowOf(screen).lastRequestedPermission.requestedPermissions)
        assertEquals(external.url, store.read()?.dashboard?.url)
        assertEquals("sealed-hook", store.read()?.installId)
    }

    @Test fun registeredKioskCanReachLookupAndChangingWifiBlocksConfirmation() {
        wifi("Home")
        org.junit.Assume.assumeTrue(Product.kiosk)
        store.save(registeredHome(kiosk = true))
        val screen = launch()
        screen.unlockSettings()
        chooseSetting(R.id.openSettings, R.id.dashboardSettings, R.id.editInternal)
        assertNotNull(screen.findViewById<View>(R.id.internalAddress))
        screen.draft.localCandidate = checkNotNull(Dashboard.forSetup("http://192.168.4.22:8123/portal?area=1#light"))
        screen.draft.go(Step.CONFIRM_LOCAL)
        wifi("Other")
        screen.tap(R.id.acceptInternal)
        assertEquals(Step.ERROR, screen.draft.step)
        assertEquals(Problem.NETWORK, screen.draft.failure)
        assertEquals(external.url, store.read()?.dashboard?.url)
        assertTrue(checkNotNull(store.read()).display.kiosk)
    }

    @Test fun connectOverCellularOffersRemoteEntryWithoutLocalDiscovery() {
        val caps = ShadowNetworkCapabilities.newInstance()
        shadowOf(caps).addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
        shadowOf(manager).setNetworkCapabilities(checkNotNull(manager.activeNetwork), caps)
        shadowOf(app).denyPermissions(Manifest.permission.ACCESS_LOCAL_NETWORK)
        val screen = launch()
        assertNull(screen.findViewById<View>(R.id.manual))
        assertNotNull(screen.findViewById<View>(R.id.learn))
        screen.tap(R.id.search)
        assertEquals(Step.MANUAL, screen.draft.step)
        screen.onBackPressedDispatcher.onBackPressed()
        assertEquals(Step.WELCOME, screen.draft.step)
        screen.tap(R.id.search)
        screen.findViewById<EditText>(R.id.address).setText(link)
        screen.tap(R.id.open)
        assertEquals(Step.LOGIN, screen.draft.step)
        assertTrue(shadowOf(checkNotNull(screen.web(R.id.login))).lastLoadedUrl.startsWith("$link/auth/authorize?"))
        assertNull(shadowOf(screen).lastRequestedPermission)
        assertNull(store.read())
    }

    private fun MainActivity.enterHttp(address: Dashboard = local) {
        tap(R.id.learn)
        tap(R.id.manual)
        findViewById<EditText>(R.id.address).setText(address.url)
        tap(R.id.open)
        assertNull(web(R.id.login))
        (ShadowDialog.getLatestDialog() as AlertDialog).getButton(DialogInterface.BUTTON_POSITIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(Step.LOGIN, draft.step)
        val login = assertNotNull(web(R.id.login))
        assertTrue(shadowOf(login).lastLoadedUrl.startsWith(address.origin + "/auth/authorize?"))
        assertNull(findViewById<View>(R.id.mostSecure))
        assertNull(findViewById<View>(R.id.homeWifi))
        assertNull(shadowOf(this).lastRequestedPermission)
    }

    private fun MainActivity.registerForTest(remote: String? = null) {
        draft.grant = Grant("test", "test", 120)
        draft.go(Step.NAME)
        assertNull(findViewById<View>(R.id.lessSecure))
        draft.registered(Registration("test_installation", remote)) { _, _ -> error("Missing security choice") }
        assertEquals(Step.LOCAL, draft.step)
        if (remote != null && !findViewById<android.widget.CheckBox>(R.id.useCloud).isChecked) tap(R.id.useCloud)
        tap(R.id.next)
        assertEquals(Step.LOCATION, draft.step)
        assertNull(findViewById<View>(R.id.mostSecure))
        tap(R.id.skipLocation)
        assertEquals(Step.SECURITY, draft.step)
        assertNull(draft.setupNetwork)
        assertNull(draft.security)
        assertFalse(findViewById<View>(R.id.next).isEnabled)
        assertNull(findViewById<View>(R.id.homeWifi))
        assertNull(store.read())
    }

    private fun loseNetwork() {
        val active = checkNotNull(manager.activeNetwork)
        shadowOf(manager).setActiveNetworkInfo(null)
        shadowOf(manager).networkCallbacks.toList().forEach { it.onLost(active) }
    }

    @Test fun httpRegistrationMustSucceedBeforeEitherLevelIsOffered() {
        wifi("Home")
        shadowOf(app).denyPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse.Builder().body("""{"access_token":"access","refresh_token":"refresh","expires_in":120}""").build())
            server.enqueue(MockResponse.Builder().body("""{"version":"test","components":["smartqasa_view"]}""").build())
            val screen = launch()
            screen.enterHttp(checkNotNull(Dashboard.forSetup("http://127.0.0.1:" + server.port)))
            val login = assertNotNull(screen.web(R.id.login))
            val state = Uri.parse(shadowOf(login).lastLoadedUrl).getQueryParameter("state")
            val callback = object : WebResourceRequest {
                override fun getUrl() = Uri.parse(Authorization.RETURN + "?code=fixture&state=" + state)
                override fun getMethod() = "GET"
                override fun isForMainFrame() = true
                override fun hasGesture() = false
                override fun isRedirect() = true
                override fun getRequestHeaders() = emptyMap<String, String>()
            }
            fun expect(step: Step) {
                for (attempt in 1..500) {
                    shadowOf(Looper.getMainLooper()).idle()
                    if (screen.draft.step != Step.CHECKING) break
                    Thread.sleep(10)
                }
                assertEquals(step, screen.draft.step)
            }
            assertTrue(login.webViewClient.shouldOverrideUrlLoading(login, callback))
            expect(Step.NAME)
            screen.findViewById<EditText>(R.id.name).setText("Test Panel")
            // Simulate an integration error at the registration boundary. Real Keystore enrollment is instrumented.
            screen.draft.fail(Problem.INTEGRATION, Step.NAME)
            expect(Step.ERROR)
            assertEquals(Problem.INTEGRATION, screen.draft.failure)
            assertNull(screen.findViewById<View>(R.id.mostSecure))
            assertNull(screen.findViewById<View>(R.id.lessSecure))
            assertNull(store.read())
            screen.tap(R.id.retry)
            expect(Step.NAME)
            screen.draft.registered(Registration("fixture", null)) { _, _ -> error("Missing choice") }
            expect(Step.LOCAL)
            screen.tap(R.id.next)
            expect(Step.LOCATION)
            screen.tap(R.id.skipLocation)
            expect(Step.SECURITY)
            assertNotNull(screen.findViewById<View>(R.id.mostSecure))
            assertNotNull(screen.findViewById<View>(R.id.lessSecure))
            assertNull(shadowOf(screen).lastRequestedPermission)
            assertNull(store.read())
            assertEquals(2, server.requestCount)
            assertEquals(listOf("/auth/token", "/api/config"), List(2) { server.takeRequest().url.encodedPath })
        }
    }

    @Test fun httpSecurityComesAfterSignInAndRegistrationAndMostSecureRequiresHome() {
        wifi("Home")
        val screen = launch()
        screen.enterHttp()
        screen.registerForTest()
        screen.tap(R.id.mostSecure)
        assertEquals(HttpSecurity.MOST_SECURE, screen.draft.security)
        assertTrue(screen.findViewById<View>(R.id.next).isEnabled)
        screen.tap(R.id.next)
        assertEquals(Step.NETWORK, screen.draft.step)
        assertEquals("Home", screen.findViewById<EditText>(R.id.wifiName).text.toString())
        assertNull(screen.findViewById<View>(R.id.homeEthernet))
        assertNull(screen.findViewById<View>(R.id.homeVpn))
        wifi("Cafe", notify = false)
        screen.tap(R.id.homeWifi)
        assertEquals(Step.NETWORK, screen.draft.step)
        assertNull(store.read())
        screen.tap(R.id.back)
        assertEquals(Step.SECURITY, screen.draft.step)
        assertTrue(screen.findViewById<RadioButton>(R.id.mostSecure).isChecked)
    }

    @Test fun initialHttpSignInStopsOnNetworkLossAndNeverSavesTemporaryAccess() {
        wifi("Home")
        val screen = launch()
        screen.enterHttp()
        loseNetwork()
        assertEquals(Step.ERROR, screen.draft.step)
        assertEquals(Problem.NETWORK, screen.draft.failure)
        assertNull(screen.web(R.id.login))
        screen.tap(R.id.retry)
        assertNull(screen.web(R.id.login))
        assertTrue((ShadowDialog.getLatestDialog() as AlertDialog).isShowing)
        assertNull(store.read())
    }

    @Test fun linkIsOptionalAndChoosingMostSecureGoesStraightToHomeNetwork() {
        wifi("Home")
        shadowOf(app).denyPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        val screen = launch()
        screen.enterHttp()
        screen.registerForTest(link)
        screen.tap(R.id.lessSecure)
        assertEquals(screen.getString(R.string.allow_any), screen.findViewById<TextView>(R.id.next).text)
        assertNull(shadowOf(screen).lastRequestedPermission)
        assertTrue(screen.draft.auto)
        assertTrue(screen.findViewById<RadioButton>(R.id.lessSecure).isChecked)
        screen.tap(R.id.mostSecure)
        screen.tap(R.id.next)
        assertEquals(Step.NETWORK, screen.draft.step)
        screen.tap(R.id.homeWifi)
        assertTrue(Manifest.permission.ACCESS_FINE_LOCATION in shadowOf(screen).lastRequestedPermission.requestedPermissions)
        wifi("Home", vpn = true)
        assertNull(screen.findViewById<View>(R.id.homeWifi))
        assertNotNull(screen.findViewById<View>(R.id.homeVpn))
        screen.tap(R.id.back)
        assertEquals(Step.SECURITY, screen.draft.step)
        assertNull(store.read())
    }

    @Test fun savedHomeSwitchesToApprovedLinkAndReturnsEvenAfterALoadError() {
        wifi("Home")
        store.save(Configuration(local, DisplayMode(), network = home, remote = link))
        val screen = launch()
        fun loaded() = shadowOf(assertNotNull(screen.web())).lastLoadedUrl
        assertEquals(local.url, loaded())
        wifi("Cafe")
        assertEquals(link + local.path, loaded())
        val page = assertNotNull(screen.web())
        page.webViewClient.onPageStarted(page, "https://unexpected.example/", null)
        assertNull(screen.web())
        wifi("Home")
        assertEquals(local.url, loaded())
        wifi("Home", vpn = true)
        assertEquals(link + local.path, loaded())
        assertEquals(home, store.read()?.network)
    }

    @Test fun savedLocalOnlyHomeBlocksAwayThenReconnectsAndStopsInBackground() {
        wifi("Cafe")
        store.save(Configuration(local, DisplayMode(), network = home))
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val screen = controller.get()
        assertNull(screen.web())
        wifi("Home")
        assertEquals(local.url, shadowOf(assertNotNull(screen.web())).lastLoadedUrl)
        controller.pause().stop()
        assertNull(screen.web())
        wifi("Cafe")
        controller.restart().start().resume()
        assertNull(screen.web())
        wifi("Home")
        assertEquals(local.url, shadowOf(assertNotNull(screen.web())).lastLoadedUrl)
    }

    @Test fun previousAnyNetworkChoicePromptsWithoutLosingTheSavedHome() {
        wifi("Home")
        store.save(Configuration(local, DisplayMode(), network = "any"))
        val screen = launch()
        assertNull(screen.web())
        assertEquals(screen.getString(R.string.choose_security), screen.findViewById<TextView>(R.id.retry).text)
        screen.tap(R.id.retry)
        assertEquals(Step.SECURITY, screen.draft.step)
        assertNull(screen.draft.security)
        assertTrue(screen.draft.networkEdit)
        screen.tap(R.id.back)
        assertEquals(local.url, store.read()?.dashboard?.url)
        assertNull(screen.web())
        screen.tap(R.id.retry)
        screen.tap(R.id.mostSecure)
        screen.tap(R.id.next)
        screen.tap(R.id.homeWifi)
        assertEquals(home, store.read()?.network)
        assertEquals(local.url, shadowOf(assertNotNull(screen.web())).lastLoadedUrl)
    }

    @Test fun lessSecurePersistsWithoutLocationAndCanBeChangedToMostSecure() {
        wifi("Home")
        shadowOf(app).denyPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        store.save(Configuration(local, DisplayMode(), network = "any"))
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val screen = controller.get()
        screen.tap(R.id.retry)
        screen.tap(R.id.lessSecure)
        assertEquals("any", store.read()?.network)
        screen.tap(R.id.next)
        assertEquals(HomeNetwork.LESS_SECURE, store.read()?.network)
        assertNull(shadowOf(screen).lastRequestedPermission)
        assertEquals(local.url, shadowOf(assertNotNull(screen.web())).lastLoadedUrl)
        controller.pause().stop().destroy()
        wifi("Cafe")
        val reopened = launch()
        assertEquals(local.url, shadowOf(assertNotNull(reopened.web())).lastLoadedUrl)
        wifi("Home")
        reopened.openPhoneDrawer()
        chooseSetting(R.id.openSettings, R.id.editNetwork)
        assertTrue(reopened.findViewById<RadioButton>(R.id.lessSecure).isChecked)
        reopened.tap(R.id.mostSecure)
        reopened.tap(R.id.next)
        reopened.tap(R.id.homeWifi)
        assertEquals(home, store.read()?.network)
        wifi("Cafe")
        assertNull(reopened.web())
    }

    @Test fun lessSecureNeverReadsWifiOrExtendsToHttpRemoteControls() {
        val routes = HomeRoutes(app, launch().lifecycle) { error("Should not request the network name") }
        val saved = Configuration(local, DisplayMode(), network = HomeNetwork.LESS_SECURE)
        assertEquals(local, routes.resolve(saved))
        assertNull(routes.resolve(saved, push = true))
        val linked = Configuration(local, DisplayMode(), network = HomeNetwork.LESS_SECURE, remote = link)
        assertEquals(link + local.path, routes.resolve(linked)?.url)
        assertEquals(link, routes.resolve(linked, push = true)?.origin)
    }

    @Test fun choosingHomeNetworkFromServerSettingsKeepsTheDeviceAndUsesThePrivateIpOnlyAtHome() {
        wifi("New home")
        val display = DisplayMode(kiosk = Product.kiosk, keepAwake = false, brightness = 36)
        val address = "http://192.168.1.50:8123"
        val saved = Configuration(external, display, "sealed", home, link, "fixture", reports = true,
            internalOrigin = address, localAccess = true)
        store.save(saved)
        val screen = launch()
        if (Product.kiosk) screen.unlockSettings() else screen.openPhoneDrawer()
        chooseSetting(R.id.openSettings, R.id.dashboardSettings, R.id.homeNetwork)
        assertEquals(Step.NETWORK, screen.draft.step)
        assertEquals("New home", screen.findViewById<EditText>(R.id.wifiName).text.toString())
        assertEquals(home, store.read()?.network)
        screen.tap(R.id.homeWifi)
        val updated = assertNotNull(store.read())
        assertNull(screen.draft.step)
        val selected = checkNotNull(HomeNetwork.wifi("New home"))
        assertEquals(selected, updated.network)
        assertEquals(address + external.path, updated.route(selected)?.url)
        assertEquals(link + external.path, updated.route(home)?.url)
        assertEquals(link + external.path, updated.route(null)?.url)
        assertFalse(updated.localAccess)
        assertEquals(saved.installId, updated.installId)
        assertEquals(saved.credential, updated.credential)
        assertEquals(saved.display, updated.display)
        assertEquals(saved.reports, updated.reports)
        if (Product.kiosk) assertTrue(screen.testPin(enroll = false).check("4792", 10))
    }

    @Test fun enteringPrivateIpWithoutAHomeRuleReturnsToTheSameDraftBeforeSaving() {
        wifi("Home")
        val saved = registeredHome(kiosk = Product.kiosk).copy(network = null)
        store.save(saved)
        val screen = launch()
        if (Product.kiosk) screen.unlockSettings() else screen.openPhoneDrawer()
        chooseSetting(R.id.openSettings, R.id.dashboardSettings, R.id.editInternal)
        val address = "http://192.168.1.50:8123"
        screen.findViewById<EditText>(R.id.internalUrl).setText(address)
        screen.tap(R.id.saveAddress)
        assertEquals(Step.NETWORK, screen.draft.step)
        screen.tap(R.id.homeWifi)
        assertEquals(Step.INTERNAL, screen.draft.step)
        assertEquals(home, screen.draft.homeRule)
        assertEquals(address, screen.findViewById<EditText>(R.id.internalUrl).text.toString())
        assertTrue(saved.sameDelivery(checkNotNull(store.read())))
        screen.tap(R.id.back)
        assertTrue(saved.sameDelivery(checkNotNull(store.read())))
    }

    @Test fun updateOfLegacyNetworkKeepsSealedSecretsRegistrationAndOptOut() {
        wifi("Home")
        store.save(Configuration(local, DisplayMode(), "sealed-session", "any",
            installId = "sealed-hook", reports = false))
        val screen = launch()
        assertNull(screen.web())
        screen.tap(R.id.retry)
        screen.tap(R.id.mostSecure)
        screen.tap(R.id.next)
        screen.tap(R.id.homeWifi)
        val saved = assertNotNull(store.read())
        assertEquals(home, saved.network)
        assertEquals("sealed-session", saved.credential)
        assertEquals("sealed-hook", saved.installId)
        assertEquals(false, saved.reports)
        assertNull(saved.route("wifi:Other"))
    }

    @Test fun ethernetAndVpnEachRequireTheirOwnExplicitChoice() {
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_LOCAL_NETWORK)
        val caps = ShadowNetworkCapabilities.newInstance()
        shadowOf(caps).addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
        shadowOf(manager).setNetworkCapabilities(checkNotNull(manager.activeNetwork), caps)
        store.save(Configuration(local, DisplayMode(), network = "any"))
        val screen = launch()
        screen.tap(R.id.retry)
        screen.tap(R.id.mostSecure)
        screen.tap(R.id.next)
        assertNull(screen.findViewById<View>(R.id.homeWifi))
        screen.tap(R.id.homeEthernet)
        assertEquals(HomeNetwork.ETHERNET, store.read()?.network)
        assertNull(shadowOf(screen).lastRequestedPermission)
        assertNotNull(screen.web())
        wifi("Home", vpn = true)
        assertNull(screen.web())
        screen.tap(R.id.options)
        chooseSetting(R.id.openSettings, R.id.editNetwork)
        screen.tap(R.id.next)
        screen.tap(R.id.homeVpn)
        assertEquals(HomeNetwork.VPN, store.read()?.network)
        assertNotNull(screen.web())
        wifi("Home")
        assertNull(screen.web())
        wifi("Other", vpn = true)
        assertNotNull(screen.web())
    }

    @Test fun previouslyRestrictedEthernetApprovalsStillRequireTheSameGateway() {
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_LOCAL_NETWORK)
        val caps = ShadowNetworkCapabilities.newInstance()
        shadowOf(caps).addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
        val active = checkNotNull(manager.activeNetwork)
        shadowOf(manager).setNetworkCapabilities(active, caps)
        fun wired(gateway: String) {
            // Build Android framework routes as returned by ConnectivityManager on a wired panel.
            val ctor = RouteInfo::class.java.getConstructor(IpPrefix::class.java, InetAddress::class.java)
            val links = LinkProperties()
            links.addRoute(ctor.newInstance(IpPrefix(InetAddress.getByName("192.168.2.0"), 24), null))
            links.addRoute(ctor.newInstance(IpPrefix(InetAddress.getByName("0.0.0.0"), 0), InetAddress.getByName(gateway)))
            shadowOf(manager).setLinkProperties(active, links)
            shadowOf(manager).networkCallbacks.toList().forEach { it.onLinkPropertiesChanged(active, links) }
        }
        wired("192.168.2.1")
        val pinned = HomeNetwork.wired("192.168.2.0/24", "192.168.2.1")
        store.save(Configuration(local, DisplayMode(), network = pinned))
        val screen = launch()
        assertNotNull(screen.web())
        assertNull(shadowOf(screen).lastRequestedPermission)
        wired("192.168.2.254")
        assertNull(screen.web())
        assertEquals(pinned, store.read()?.network)
        wired("192.168.2.1")
        assertNotNull(screen.web())
    }

    @Test fun deviceRegistrationCannotContinueIfTheNetworkChangesAfterSignIn() {
        wifi("Home")
        val screen = launch()
        screen.enterHttp()
        screen.draft.grant = Grant("test", "test", 120)
        screen.draft.go(Step.NAME)
        loseNetwork()
        assertEquals(Step.ERROR, screen.draft.step)
        assertEquals(Problem.NETWORK, screen.draft.failure)
        assertNull(screen.draft.grant)
        assertNull(store.read())
    }

    @Test fun choosingTheCurrentHomeAgainAlsoRenewsTheExistingRegistration() {
        wifi("Home")
        store.save(Configuration(external, DisplayMode(kiosk = Product.kiosk), "sealed", home, installId = "device"))
        val current = store.signedOut(checkNotNull(store.read()))
        val screen = launch()
        screen.draft.start(current)
        screen.draft.go(Step.MANUAL)
        screen.tap(R.id.open)
        assertTrue(screen.draft.reauth)
        assertEquals(Step.LOGIN, screen.draft.step)
        assertEquals("device", screen.draft.saved?.installId)
    }

    @Test fun verifiedLoginCompletesWithoutOverwritingTheHomeChoices() {
        wifi("Home")
        store.save(Configuration(local, DisplayMode(kiosk = Product.kiosk), "sealed", home, installId = "device",
            localAccess = true, reports = true, commands = true, remoteUpdates = true, capture = true))
        val screen = launch()
        val current = checkNotNull(store.read())
        screen.draft.apply {
            saved = current
            mode = current.display
            site = current.dashboard
            reauth = true
            authOrigin = local.origin
            grant = Grant("access", "refresh", 120)
            renewedCredential = "new"
            go(Step.DONE)
        }
        val renewed = checkNotNull(store.read())
        assertEquals("new", renewed.credential)
        assertTrue(renewed.localAccess)
        assertEquals(Product.managed, renewed.remoteUpdates)
        assertEquals(Product.kiosk, renewed.capture)
        assertFalse(screen.draft.reauth)
        assertNull(screen.draft.renewedCredential)
    }

    @Test fun firstLoginNeedsItsOriginalNetworkAndReauthenticationUsesTheSavedRule() {
        wifi("Cafe")
        val routes = HomeRoutes(app, launch().lifecycle)
        val saved = Configuration(local, DisplayMode(), network = home, remote = link)
        val original = checkNotNull(manager.activeNetwork)
        val login = LoginRoute(routes, local, null, original)
        assertEquals(local, login.resolve())
        assertNull(LoginRoute(routes, local, null, null).resolve())
        val again = LoginRoute(routes, local, saved, original)
        assertEquals(link, again.resolve()?.origin)
        assertEquals(Problem.NETWORK, assertFailsWith<ConnectionFailure> { again.check(local) }.problem)
        wifi("Home")
        assertEquals(local, again.resolve())
        loseNetwork()
        assertEquals(Problem.NETWORK, assertFailsWith<ConnectionFailure> { login.check(local) }.problem)
    }

    @Test fun tlsSkipsSecurityAndRenewingAnExistingProfileKeepsItsRule() {
        val state = SetupState()
        val secure = checkNotNull(Dashboard.forSetup("https://ha.example.org"))
        state.start(null)
        state.site = secure
        state.grant = Grant("test", "test", 120)
        var finished = false
        state.registered(Registration("hook", null)) { _, _ -> error("Expected the location choice") }
        assertEquals(Step.LOCATION, state.step)
        state.afterLocation(false) { policy, remote ->
            assertNull(policy)
            assertNull(remote)
            finished = true
        }
        assertTrue(finished)
        state.start(Configuration(local, DisplayMode(), network = home, remote = link, installId = "hook"),
            signInAgain = true)
        state.grant = Grant("test", "test", 120)
        finished = false
        state.registered(Registration("hook", null)) { policy, remote ->
            assertEquals(home, policy)
            assertEquals(link, remote)
            finished = true
        }
        assertTrue(finished)
    }

    @Test fun changedRouteBlocksTokenExchangeRegistrationAndReportsBeforeTransmission() {
        wifi("Home")
        val screen = launch()
        var current: String? = home
        val routes = HomeRoutes(app, screen.lifecycle) { current }
        MockWebServer().use { server ->
            server.start()
            val address = checkNotNull(Dashboard.forSetup("http://127.0.0.1:" + server.port))
            val saved = Configuration(address, DisplayMode(), network = home, remote = link)
            val api = HomeAssistant(address) { routes.check(saved, address) }
            server.enqueue(MockResponse.Builder().body("""{"access_token":"test","refresh_token":"test","expires_in":120}""").build())
            current = null
            val session = com.smartqasa.view.connection.Session(routes, saved, address)
            fun denied(call: () -> Any) {
                assertEquals(Problem.NETWORK, assertFailsWith<ConnectionFailure> { call() }.problem)
            }
            denied { api.authorize("test") }
            denied { session.checkRoute() }
            denied { api.refresh("test") }
            denied { kotlinx.coroutines.runBlocking { session.connected("test") { Unit } } }
            assertEquals(0, server.requestCount)
            current = home
            val changing = HomeAssistant(address) {
                if (server.requestCount > 0) current = "wifi:Cafe"
                routes.check(saved, address)
            }
            denied { changing.authorize("test") }
            assertEquals(1, server.requestCount)
            assertEquals("/auth/token", server.takeRequest().url.encodedPath)
        }
    }
}
