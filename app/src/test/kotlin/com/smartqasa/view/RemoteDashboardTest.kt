package com.smartqasa.view

import android.app.KeyguardManager
import android.os.Build
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.webkit.ValueCallback
import android.webkit.WebView
import com.smartqasa.view.browser.DashboardSurface
import com.smartqasa.view.connection.Session
import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.core.DisplayMode
import com.smartqasa.view.kiosk.KioskScreen
import com.smartqasa.view.mobile.Delivery
import com.smartqasa.view.mobile.ViewClient
import java.time.Instant
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31, 37])
class RemoteDashboardTest {
    private val site = checkNotNull(Dashboard.forSetup("https://home.example.org/smartqasa-dash/kitchen"))
    private val home = Configuration(site, DisplayMode(kiosk = true), "fixture",
        installId = "tablet", remoteDisplay = true, reports = true)

    private inner class Page(host: MainActivity) : WebView(host) {
        val screen = ReflectionHelpers.getField<KioskScreen>(host, "screen")
        var address = site.url
        var answer: String? = "active"
        var delayed: ValueCallback<String>? = null
        var requests = 0
        override fun getUrl() = address
        override fun evaluateJavascript(script: String, callback: ValueCallback<String>?) {
            when (script) {
                DashboardSurface.STATUS -> {
                    if (answer == null) delayed = callback else callback?.onReceiveValue("\"$answer\"")
                }
                DashboardSurface.dashboardEvent(site.origin) -> {
                    assertFalse(screen.covered)
                    requests++
                }
                else -> assertFalse("smartqasa-view-motion-v1" in script)
            }
        }
    }

    private fun dashboard(checks: MainActivity.(Page, DashboardSurface) -> Unit) {
        assumeTrue(Product.kiosk)
        val app = RuntimeEnvironment.getApplication()
        if (Build.VERSION.SDK_INT < 33)
            shadowOf(app).grantPermissions(app.packageName + ".DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
        // A local WebView fixture replaces Chromium. No actual connection or camera access.
        val store = SettingsStore(app)
        store.save(home.copy(credential = null, installId = null))
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup().windowFocusChanged(true)
        val host = controller.get()
        try {
            val view = Page(host)
            val browser = host.findViewById<ViewGroup>(R.id.browser)
            browser.removeAllViews()
            browser.addView(view, 480, 270)
            host.findViewById<View>(R.id.loading).visibility = View.GONE
            store.save(home)
            ReflectionHelpers.setField(host, "config", home)
            ReflectionHelpers.setField(host, "web", view)
            ReflectionHelpers.setField(host, "authenticatedPage", view)
            ReflectionHelpers.setStaticField(Delivery::class.java, "connected", true)
            ReflectionHelpers.callInstanceMethod<Unit>(host, "observeDashboard",
                ClassParameter.from(WebView::class.java, view), ClassParameter.from(Configuration::class.java, home),
                ClassParameter.from(Dashboard::class.java, site))
            val observer = ReflectionHelpers.getField<DashboardSurface>(host, "surface")
            assertTrue(observer.engaged)
            assertFalse(view.screen.motionApproved)
            host.checks(view, observer)
        } finally {
            ReflectionHelpers.setStaticField(Delivery::class.java, "connected", false)
            controller.pause().stop().destroy()
        }
    }

    private fun MainActivity.send(action: String) {
        val client = ReflectionHelpers.callInstanceMethod<ViewClient>(this, "getClient")
        val session = Session.forDelivery(client.routes, home, site) {}
        val packet = JSONObject().put("kind", "command").put("message", "view_maintenance")
            .put("data", JSONObject().put("command", action).put("request_id", "display_$action")
                .put("issued_at", Instant.now().epochSecond))
        runBlocking { client.handle(packet, home, session, negotiated = true) }
    }

    @Test fun remoteDashboardIsNotMotionAndWaitsForDashAfterBlank() = dashboard { view, observer ->
        val client = ReflectionHelpers.callInstanceMethod<ViewClient>(this, "getClient")
        val content = ReflectionHelpers.getField<() -> String>(client, "displayState")
        assertEquals("Screensaver", content())
        send("screen_off")
        assertEquals("Blank", content())
        assertEquals(0, view.requests)
        view.answer = null
        send("screen_on")
        assertEquals(1, view.requests)
        assertFalse(view.screen.covered)
        assertTrue(observer.engaged)
        assertEquals("Screensaver", content())
        shadowOf(Looper.getMainLooper()).idleFor(600, TimeUnit.MILLISECONDS)
        checkNotNull(view.delayed).onReceiveValue("\"ready\"")
        assertEquals("Screensaver", content())
        view.answer = "ready"
        shadowOf(Looper.getMainLooper()).idleFor(600, TimeUnit.MILLISECONDS)
        assertEquals("Dashboard", content())
        assertEquals(1, view.requests)
    }

    @Test fun onlyTheApprovedCommandTargetsTheCurrentAuthenticatedDash() = dashboard { view, observer ->
        view.screen.blank()
        view.screen.wake()
        assertEquals(0, view.requests)
        for (url in listOf(site.origin + "/profile", site.origin + "/smartqasa-dash-extra",
            "https://elsewhere.example.org/smartqasa-dash")) {
            view.address = url
            observer.requestDashboard()
        }
        view.address = site.url
        val lock = shadowOf(getSystemService(KeyguardManager::class.java))
        lock.setIsDeviceLocked(true)
        observer.requestDashboard()
        lock.setIsDeviceLocked(false)
        ReflectionHelpers.setField(this, "authenticatedPage", null)
        observer.requestDashboard()
        ReflectionHelpers.setField(this, "authenticatedPage", view)
        ReflectionHelpers.setField(this, "config", home.copy(remoteDisplay = false))
        observer.requestDashboard()
        ReflectionHelpers.setField(this, "config", home)
        assertEquals(0, view.requests)
        send("screen_on")
        assertEquals(1, view.requests)
        assertTrue(observer.engaged)
    }
}
