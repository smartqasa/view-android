package com.smartqasa.view

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.net.Uri
import android.view.ViewGroup
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import com.smartqasa.view.browser.DashboardClient
import com.smartqasa.view.browser.Problem
import com.smartqasa.view.connection.Session
import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.core.DisplayMode
import com.smartqasa.view.mobile.Command
import com.smartqasa.view.mobile.Delivery
import com.smartqasa.view.mobile.RestartRecovery
import com.smartqasa.view.mobile.ViewClient
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37])
class MissingDashboardTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val site = checkNotNull(Dashboard.forSetup("https://home.example.org/"))
    private val home = Configuration(site, DisplayMode(kiosk = true), "sealed", installId = "tablet",
        reports = true, commands = true)
    private val other = checkNotNull(Dashboard.forSetup("https://other.example.org/"))
    private fun request(page: Dashboard, main: Boolean = true, redirect: Boolean = false) =
        object : WebResourceRequest {
            override fun getUrl() = Uri.parse(page.url)
            override fun getMethod() = "GET"
            override fun isForMainFrame() = main
            override fun hasGesture() = false
            override fun isRedirect() = redirect
            override fun getRequestHeaders() = emptyMap<String, String>()
        }

    private fun failure(code: Int) = WebResourceResponse("text/plain", "UTF-8", code, "Failed", emptyMap(), null)

    @Test fun onlyATrustedMissingMainDocumentStartsRecovery() {
        val web = WebView(app)
        var recoveries = 0
        var permitted = true
        val errors = mutableListOf<Problem>()
        val browser = DashboardClient(site, true, { false }, {}, { errors.add(it) }, {}, {},
            permitted = { permitted }, missingDashboard = { assertEquals(site, it); recoveries++ })
        browser.onReceivedHttpError(web, request(site, main = false), failure(404))
        browser.onReceivedHttpError(web, request(other), failure(404))
        browser.onReceivedHttpError(web, request(checkNotNull(Dashboard.parse(site.origin + "/auth/login"))), failure(404))
        browser.onReceivedHttpError(web, request(site, redirect = true), failure(404))
        for (code in listOf(401, 403, 500)) browser.onReceivedHttpError(web, request(site), failure(code))
        permitted = false
        browser.onReceivedHttpError(web, request(site), failure(404))
        assertEquals(0, recoveries)
        assertEquals(7, errors.size)
        permitted = true
        browser.onReceivedHttpError(web, request(site), failure(404))
        val signedIn = checkNotNull(Dashboard.parse(site.forFrontend()))
        browser.onReceivedHttpError(web, request(signedIn), failure(410))
        assertEquals(2, recoveries)
        web.destroy()
    }

    @Test fun changingRegistrationGrantPathOwnerOrOriginWithdrawsAccess() {
        val recovery = RestartRecovery(home, site.origin)
        fun allowed(config: Configuration) = recovery.allowed(config, site.origin, null, true)
        assertTrue(allowed(home))
        for (changed in listOf(home.copy(commands = false), home.copy(reports = false),
            home.copy(installId = null), home.copy(installId = "another"), home.copy(credential = "another"),
            home.copy(display = DisplayMode(kiosk = false)), home.copy(dashboard = checkNotNull(site.withPath("/other"))),
            home.copy(dashboard = other))) assertFalse(allowed(changed))
        assertFalse(recovery.allowed(home, other.origin, null, true))
        assertFalse(recovery.allowed(home, site.origin, null, false))
        val local = Configuration(checkNotNull(Dashboard.forSetup("http://192.168.1.2:8123/")),
            DisplayMode(kiosk = true), "sealed", network = "wifi:home", installId = "tablet",
            commands = true, reports = true, localAccess = true)
        val origin = local.dashboard.origin
        val access = RestartRecovery(local, origin)
        assertTrue(access.allowed(local, origin, local.network, true))
        assertFalse(access.allowed(local, origin, null, true))
        assertFalse(access.allowed(local.copy(localAccess = false), origin, local.network, true))
    }

    @Test fun actualPageFailureDropsWebViewAndCanRestartOnlyWithFocusAndCurrentGrant() {
        val store = SettingsStore(app)
        val admin = ComponentName(app, "com.smartqasa.view.mobile.ViewAdmin")
        shadowOf(app.getSystemService(DevicePolicyManager::class.java)).apply {
            setActiveAdmin(admin)
            setDeviceOwner(admin)
        }
        // No real signing key or HA connection. Simulate only the confirmed command below.
        store.save(home.copy(credential = null, installId = null))
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup().windowFocusChanged(true)
        val host = controller.get()
        try {
            val client = ReflectionHelpers.callInstanceMethod<ViewClient>(host, "getClient")
            val browser = host.findViewById<ViewGroup>(R.id.browser)
            // The temporary retry target must never replace the configured root at next launch.
            ReflectionHelpers.setField(host, "retryPortal", true)
            ReflectionHelpers.callInstanceMethod<Void?>(host, "loadHome")
            val retry = ReflectionHelpers.getField<Dashboard>(host, "selected")
            assertEquals("/smartqasa-portal", retry.path)
            val web = browser.getChildAt(0) as WebView
            val signedIn = checkNotNull(Dashboard.parse(retry.forFrontend()))
            web.webViewClient.onReceivedHttpError(web, request(signedIn), failure(404))
            assertFalse(ReflectionHelpers.getField(host, "retryPortal"))
            assertEquals(0, browser.childCount)
            assertEquals(Problem.ADDRESS, ReflectionHelpers.getField(host, "issue"))
            val failure = ReflectionHelpers.getField<RestartRecovery>(host, "missingDashboard")
            assertEquals(site.origin, failure.origin)
            assertFalse(failure.allowed(home, site.origin, null, true))
            // Substitute the signed-in profile for the activity-only test. The socket handshake is
            // exercised separately in ChannelTest with a synthetic registration.
            store.save(home)
            ReflectionHelpers.setField(host, "config", home)
            ReflectionHelpers.setField(host, "missingDashboard", RestartRecovery(home, site.origin))
            client.stop()
            ReflectionHelpers.setStaticField(Delivery::class.java, "connected", true)
            var serial = 0
            fun send(command: Command) {
                val packet = JSONObject().put("kind", "command").put("message", "view_maintenance")
                    .put("data", JSONObject().put("command", command.name.lowercase())
                        .put("request_id", "missing_${++serial}").put("issued_at", Instant.now().epochSecond))
                runBlocking { client.handle(packet, home, Session.guarded(home, site) {}, negotiated = true) }
            }
            val journal = host.getSharedPreferences("maintenance", 0)
            fun clearRateLimit() { journal.edit().remove("last").commit() }
            send(Command.CLEAR_CACHE)
            assertEquals("clear cache · denied", journal.getString("outcome", null))
            clearRateLimit()
            controller.windowFocusChanged(false)
            send(Command.RESTART)
            assertEquals("restart · busy", journal.getString("outcome", null))
            controller.windowFocusChanged(true)
            clearRateLimit()
            store.save(home.copy(commands = false))
            send(Command.RESTART)
            assertNull(shadowOf(host).peekNextStartedActivity())
            clearRateLimit()
            store.save(home)
            send(Command.RESTART)
            assertEquals("restart · requested", journal.getString("outcome", null))
            assertEquals(host.componentName, shadowOf(host).nextStartedActivity.component)
            assertEquals("/", checkNotNull(store.read()).dashboard.path)
        } finally {
            ReflectionHelpers.setStaticField(Delivery::class.java, "connected", false)
            controller.pause().stop().destroy()
        }
    }
}
