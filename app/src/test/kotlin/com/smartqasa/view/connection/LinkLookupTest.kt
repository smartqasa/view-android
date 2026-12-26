package com.smartqasa.view.connection

import android.Manifest
import android.net.ConnectivityManager
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import com.smartqasa.view.Configuration
import com.smartqasa.view.Product
import com.smartqasa.view.SettingsStore
import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.core.DisplayMode
import com.smartqasa.view.core.HomeNetwork
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37])
class LinkLookupTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val store get() = SettingsStore(app)
    private val local = checkNotNull(Dashboard.forSetup("http://homeassistant.local:8123/portal?room=1#main"))
    private val external = checkNotNull(Dashboard.forSetup("https://home.example.org/portal"))
    private val cloud = "https://fixture.ui.nabu.casa"
    private val wifi = checkNotNull(HomeNetwork.wifi("Home"))
    private var current: String? = wifi
    private val owner = object : LifecycleOwner {
        override val lifecycle = LifecycleRegistry(this)
    }

    private fun routes(): HomeRoutes {
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_LOCAL_NETWORK)
        owner.lifecycle.currentState = Lifecycle.State.STARTED
        return HomeRoutes(app, owner.lifecycle) { current }
    }

    private fun saved(site: Dashboard = local, rule: String? = wifi) =
        Configuration(site, DisplayMode(kiosk = Product.kiosk), "sealed", rule, installId = "fixture").also(store::save)

    private class Reply(private val response: JSONObject) : ChannelIO {
        val sent = mutableListOf<JSONObject>()
        override fun send(message: JSONObject) { sent.add(message) }
        override suspend fun read() = response
        override fun binary(data: ByteArray) = error("Unexpected upload")
        override fun close() = Unit
    }

    private fun result(value: Any) = JSONObject().put("id", 1).put("type", "result").put("success", true)
        .put("result", JSONObject().put("cloud", value).put("external", "https://other.ui.nabu.casa"))

    @Test fun queriesOnlyTheCurrentApprovedHomeOnceAndDoesNotSaveTheSuggestion() = runBlocking {
        val routes = routes()
        for (rule in listOf(wifi, HomeNetwork.ETHERNET, HomeNetwork.VPN, null)) {
            current = rule
            val home = saved(if (rule == null) external else local, rule)
            val visits = mutableListOf<String>()
            val wire = Reply(result("$cloud/"))
            val suggestion = home.findHomeLink(routes) { session, query ->
                visits.add(session.site.origin)
                query(wire)
            }
            assertEquals(cloud, suggestion)
            assertEquals(listOf(home.dashboard.origin), visits)
            val request = wire.sent.single()
            assertEquals(2, request.length())
            assertEquals(1, request.getInt("id"))
            assertEquals("network/url", request.getString("type"))
            val unchanged = checkNotNull(store.read())
            assertNull(unchanged.remote)
            assertEquals(home.dashboard.url, unchanged.dashboard.url)
            assertEquals(home.credential, unchanged.credential)
            assertEquals(home.installId, unchanged.installId)
        }
    }

    @Test fun acceptsCustomCloudDomainsOnlyFromThisHomesCloudField() = runBlocking {
        val routes = routes()
        val alias = "https://house.example.org"
        for (site in listOf(local, checkNotNull(Dashboard.forSetup(alias)))) {
            val home = saved(site, if (site.local) wifi else null)
            val response = result("$alias/").apply {
                getJSONObject("result").put("external", "https://something-else.example.org")
            }
            assertEquals(alias, home.findHomeLink(routes) { _, query -> query(Reply(response)) })
            assertNull(store.read()?.remote)
            assertEquals(false, store.read()?.cloud)
            assertFailsWith<ConnectionFailure> {
                home.findHomeLink(routes) { _, _ -> throw ConnectionFailure(com.smartqasa.view.browser.Problem.SESSION) }
            }
        }
    }

    @Test fun rejectsBadResponsesAndNeverUsesAnExternalAddressAsCloud() = runBlocking {
        val home = saved()
        val routes = routes()
        for (payload in listOf(result(JSONObject.NULL), result("http://fixture.ui.nabu.casa"),
            result("http://house.example.org"), result("$cloud.example.org"), result("$cloud/path"),
            result("https://192.168.1.1"), result("https://[::1]"), result("https://home.local"),
            result("https://user@house.example.org"), result("https://house.example.org:8443"),
            result("https://house.example.org?token=abc"), result("https://house.example.org#foo"),
            result("https://house.example.org/login"), result("house.example.org"), result(42),
            result(cloud).put("success", false), result(cloud).put("id", 2),
            result(cloud).put("type", "event"), result(cloud).put("result", JSONObject().put("external", cloud)))) {
            assertNull(home.findHomeLink(routes) { _, query -> query(Reply(payload)) })
        }
        val direct = saved(checkNotNull(Dashboard.forSetup(cloud)), null)
        assertNull(direct.findHomeLink(routes) { _, query -> query(Reply(result(cloud))) })
    }

    @Test fun neverConnectsOnAnUntrustedRouteOrAnInactiveProfile() = runBlocking {
        val routes = routes()
        suspend fun denied(home: Configuration) {
            var connections = 0
            assertNull(home.findHomeLink(routes) { _, _ -> connections++; null })
            assertEquals(0, connections)
        }
        denied(saved(rule = HomeNetwork.LESS_SECURE))
        val home = saved()
        denied(home.copy(installId = null))
        denied(home.copy(credential = "other"))
        denied(home.copy(display = DisplayMode(kiosk = !Product.kiosk)))
        current = "wifi:Cafe"
        denied(home)
        current = null
        denied(home)
        current = wifi
        shadowOf(app).denyPermissions(Manifest.permission.ACCESS_LOCAL_NETWORK)
        denied(home)
        val secure = saved(external, null)
        shadowOf(app.getSystemService(ConnectivityManager::class.java)).setActiveNetworkInfo(null)
        denied(secure)
    }

    @Test fun discardsLateResultsOnRouteChangeProfileReplacementOrRevocation() = runBlocking {
        val home = saved()
        val routes = routes()
        assertNull(home.findHomeLink(routes) { _, query ->
            query(Reply(result(cloud))).also { current = "wifi:Other" }
        })
        current = wifi
        assertNull(home.findHomeLink(routes) { _, query ->
            query(Reply(result(cloud))).also { store.save(home.copy(installId = "replacement")) }
        })
        store.save(home)
        assertNull(home.findHomeLink(routes) { _, query ->
            query(Reply(result(cloud))).also { store.revoke("fixture") }
        })
    }

    @Test fun unavailableIsOptionalButCancellingTheScreenStopsWork() {
        val home = saved()
        val routes = routes()
        runBlocking {
            assertNull(home.findHomeLink(routes) { _, _ -> throw IOException() })
            assertFailsWith<CancellationException> {
                home.findHomeLink(routes) { _, _ -> throw CancellationException() }
            }
        }
    }
}
