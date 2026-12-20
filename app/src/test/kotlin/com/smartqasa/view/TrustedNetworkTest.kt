package com.smartqasa.view

import android.Manifest
import android.content.DialogInterface
import android.net.ConnectivityManager
import android.net.IpPrefix
import android.net.LinkProperties
import android.net.NetworkCapabilities
import android.net.RouteInfo
import android.net.wifi.WifiManager
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.ViewModelProvider
import com.smartqasa.view.browser.Problem
import com.smartqasa.view.connection.ConnectionFailure
import com.smartqasa.view.connection.Grant
import com.smartqasa.view.connection.HomeAssistant
import com.smartqasa.view.connection.HomeRoutes
import com.smartqasa.view.connection.SetupState
import com.smartqasa.view.connection.Step
import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.core.DisplayMode
import com.smartqasa.view.core.HomeNetwork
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
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37])
class TrustedNetworkTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val store get() = SettingsStore(app)
    private val manager get() = app.getSystemService(ConnectivityManager::class.java)
    private val local = checkNotNull(Dashboard.forSetup("http://homeassistant.local:8123/dash?area=1#light"))
    private val link = "https://fixture.ui.nabu.casa"
    private val home = checkNotNull(HomeNetwork.wifi("Home"))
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

    private fun MainActivity.enterHttp() {
        tap(R.id.phone)
        tap(R.id.manual)
        findViewById<EditText>(R.id.address).setText(local.url)
        tap(R.id.open)
        assertNull(web(R.id.login))
        (ShadowDialog.getLatestDialog() as AlertDialog).getButton(DialogInterface.BUTTON_POSITIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(Step.NETWORK, draft.step)
        assertNull(web(R.id.login))
    }

    @Test fun signInNeedsConfirmationOfTheCurrentNetworkAndStopsIfItChanges() {
        wifi("Home")
        val screen = launch()
        screen.enterHttp()
        assertEquals(screen.getString(R.string.trust_wifi, "Home"), screen.findViewById<TextView>(R.id.homeWifi).text)
        assertNull(screen.findViewById<View>(R.id.homeEthernet))
        assertNull(screen.findViewById<View>(R.id.homeVpn))
        wifi("Cafe", notify = false)
        screen.tap(R.id.homeWifi)
        assertEquals(Step.NETWORK, screen.draft.step)
        assertNull(screen.web(R.id.login))
        wifi("Home")
        screen.tap(R.id.homeWifi)
        assertEquals(home, screen.draft.trustedNetwork)
        val login = assertNotNull(screen.web(R.id.login))
        assertTrue(shadowOf(login).lastLoadedUrl.startsWith(local.origin + "/auth/authorize?"))
        wifi("Cafe")
        assertEquals(Step.ERROR, screen.draft.step)
        assertEquals(Problem.NETWORK, screen.draft.failure)
        assertNull(screen.web(R.id.login))
        screen.tap(R.id.retry)
        assertNull(screen.web(R.id.login))
        assertNull(store.read())
    }

    @Test fun denyingLocationOrConnectingAVpnDoesNotEnableUntrustedSignIn() {
        wifi("Home")
        shadowOf(app).denyPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        val screen = launch()
        screen.enterHttp()
        screen.tap(R.id.homeWifi)
        assertTrue(Manifest.permission.ACCESS_FINE_LOCATION in shadowOf(screen).lastRequestedPermission.requestedPermissions)
        assertNull(screen.web(R.id.login))
        wifi("Home", vpn = true)
        assertNull(screen.findViewById<View>(R.id.homeWifi))
        assertNull(screen.findViewById<View>(R.id.homeVpn))
        assertNull(screen.web(R.id.login))
        screen.onBackPressedDispatcher.onBackPressed()
        assertEquals(Step.MANUAL, screen.draft.step)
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
        assertEquals(screen.getString(R.string.choose_network), screen.findViewById<TextView>(R.id.retry).text)
        screen.tap(R.id.retry)
        assertEquals(Step.NETWORK, screen.draft.step)
        assertTrue(screen.draft.networkEdit)
        screen.tap(R.id.back)
        assertEquals(local.url, store.read()?.dashboard?.url)
        assertNull(screen.web())
        screen.tap(R.id.retry)
        screen.tap(R.id.homeWifi)
        assertEquals(home, store.read()?.network)
        assertEquals(local.url, shadowOf(assertNotNull(screen.web())).lastLoadedUrl)
    }

    @Test fun updateOfLegacyNetworkKeepsSealedSecretsRegistrationAndOptOut() {
        wifi("Home")
        store.save(Configuration(local, DisplayMode(), "sealed-session", "any",
            webhook = "sealed-hook", reports = false))
        val screen = launch()
        assertNull(screen.web())
        screen.tap(R.id.retry)
        screen.tap(R.id.homeWifi)
        val saved = assertNotNull(store.read())
        assertEquals(home, saved.network)
        assertEquals("sealed-session", saved.credential)
        assertEquals("sealed-hook", saved.webhook)
        assertEquals(false, saved.reports)
        assertNull(saved.route("wifi:Other"))
    }

    @Test fun onlyTheConfirmedEthernetNetworkCanOpenTheHttpLogin() {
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
        val screen = launch()
        screen.enterHttp()
        assertNull(screen.findViewById<View>(R.id.homeWifi))
        screen.tap(R.id.homeEthernet)
        assertNotNull(screen.web(R.id.login))
        assertNull(shadowOf(screen).lastRequestedPermission)
        wired("192.168.2.254")
        assertNull(screen.web(R.id.login))
        assertEquals(Problem.NETWORK, screen.draft.failure)
    }

    @Test fun deviceRegistrationCannotContinueIfTheNetworkChangesAfterSignIn() {
        wifi("Home")
        val screen = launch()
        screen.enterHttp()
        screen.tap(R.id.homeWifi)
        screen.draft.grant = Grant("test", "test", 120, true)
        screen.draft.go(Step.NAME)
        wifi("Cafe")
        assertEquals(Step.ERROR, screen.draft.step)
        assertEquals(Problem.NETWORK, screen.draft.failure)
        assertNull(screen.draft.grant)
        assertNull(store.read())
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
            val grant = Grant("test", "test", 120, true)
            fun denied(call: () -> Any) {
                assertEquals(Problem.NETWORK, assertFailsWith<ConnectionFailure> { call() }.problem)
            }
            denied { api.authorize("test") }
            denied { api.register(grant, "Fixture", "id") }
            denied { api.refresh("test") }
            denied { api.webhook("test_fixture_hook_id", "update_sensor_states", emptyList<String>()) }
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
