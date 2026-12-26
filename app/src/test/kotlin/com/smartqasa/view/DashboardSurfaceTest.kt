package com.smartqasa.view

import android.net.ConnectivityManager
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.webkit.ValueCallback
import android.webkit.WebView
import com.smartqasa.view.browser.DashboardSurface
import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.core.DisplayMode
import com.smartqasa.view.core.Motion.Sensitivity
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37])
class DashboardSurfaceTest {
    private val home = checkNotNull(Dashboard.forSetup("https://home.example.org/smartqasa-portal"))
    private val app get() = RuntimeEnvironment.getApplication()
    private fun advance(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(ms, TimeUnit.MILLISECONDS)

    private inner class Page : WebView(app) {
        var address = home.url
        var state = "ready"
        var permitted = true
        var motionAllowed = true
        var ready = 0
        var failures = 0
        var defer = false
        var pending: ValueCallback<String>? = null
        val scripts = mutableListOf<String>()
        val camera = mutableListOf<Sensitivity?>()
        var signal: (() -> Unit)? = null
        val observer = DashboardSurface(this, CoroutineScope(Dispatchers.Main.immediate), home,
            current = { permitted }, ready = { ready++ }, failed = { failures++ },
            motionAllowed = { motionAllowed },
            monitor = { level, listener -> camera += level; signal = listener })

        override fun getUrl() = address
        override fun evaluateJavascript(script: String, callback: ValueCallback<String>?) {
            scripts += script
            if (defer) pending = callback else callback?.onReceiveValue("\"$state\"")
        }
    }

    @Test fun liveSensitivityChangesRebindOnlyWhenNeededAndSendOneLocalEvent() = with(Page()) {
        state = "+normal"
        observer.refresh()
        advance(1_200)
        assertTrue(observer.engaged)
        assertEquals(listOf<Sensitivity?>(Sensitivity.NORMAL), camera)
        val old = checkNotNull(signal)
        state = "low"
        advance(500)
        state = "high"
        advance(500)
        assertEquals(listOf(Sensitivity.NORMAL, null, Sensitivity.LOW, null, Sensitivity.HIGH), camera)
        old()
        assertTrue(scripts.all { it == DashboardSurface.STATUS })
        val motion = checkNotNull(signal)
        motion()
        motion()
        assertNull(camera.last())
        assertEquals(1, scripts.count { it == DashboardSurface.event(home.origin, Sensitivity.HIGH) })
        assertTrue(scripts.none { "setActive" in it || "timeoutMinutes" in it })
        state = "ready"
        advance(600)
        assertFalse(observer.engaged)
        observer.stop()
    }

    @Test fun neverSignalFromALateCameraCallback() {
        for (change in listOf("paused", "route", "url", "auth", "focus", "changed")) with(Page()) {
            state = "normal"
            observer.refresh()
            advance(5)
            val motion = checkNotNull(signal)
            when (change) {
                "paused" -> observer.stop()
                "route" -> permitted = false
                "url" -> address = "https://other.example.org/"
                "auth" -> motionAllowed = false
                "focus" -> observer.stopMotion()
                "changed" -> address = home.url + "/other"
            }
            motion()
            assertNull(camera.last())
            assertTrue(scripts.all { it == DashboardSurface.STATUS })
            observer.stop()
        }
    }

    @Test fun neverStartFromALateRendererReply() {
        for (change in listOf("paused", "route", "url", "focus")) with(Page()) {
            defer = true
            observer.refresh()
            advance(5)
            val js = checkNotNull(pending)
            when (change) {
                "paused" -> observer.stop()
                "route" -> permitted = false
                "url" -> address = home.url + "/other"
                "focus" -> observer.stopMotion()
            }
            js.onReceiveValue("\"normal\"")
            advance(50)
            assertTrue(camera.isEmpty())
            observer.stop()
        }
    }

    @Test fun stalledRendererDisarmsMotionAndIgnoresLateReplies() = with(Page()) {
        state = "low"
        observer.refresh()
        advance(5)
        val motion = checkNotNull(signal)
        defer = true
        advance(1_100)
        assertEquals(listOf(Sensitivity.LOW, null), camera)
        checkNotNull(pending).onReceiveValue("\"low\"")
        motion()
        advance(10)
        assertEquals(2, camera.size)
        assertTrue(scripts.all { it == DashboardSurface.STATUS })
        observer.stop()
    }

    @Test fun resumeAfterAndroidDialogRearmsOfflineCheckWithoutDuplicatingIt() = with(Page()) {
        observer.refresh()
        advance(30)
        observer.stop()
        permitted = false
        observer.resume()
        state = "offline"
        advance(5_000)
        assertEquals(0, failures)
        permitted = true
        observer.resume()
        repeat(4) {
            advance(900)
            observer.resume()
        }
        assertEquals(1, failures)
        observer.stop()
    }

    @Test fun offLegacyOtherAndForeignDocumentsNeverStartCamera() {
        for (value in listOf("ready", "active", "community", "off", "offline", "other", "HIGH")) with(Page()) {
            state = value
            observer.refresh()
            advance(500)
            assertTrue(camera.isEmpty())
            assertEquals(value == "active", observer.engaged)
            observer.stop()
        }
        for (url in listOf("https://other.example.org/", home.url + "-fake", home.origin + "/profile")) with(Page()) {
            address = url
            state = "high"
            observer.refresh()
            advance(500)
            assertTrue(camera.isEmpty())
            if (!url.startsWith(home.origin)) assertTrue(scripts.isEmpty())
            observer.stop()
        }
    }

    @Test fun losingSupportOrConsentReleasesTheCamera() {
        for (value in listOf("ready", "active", "community", "offline", "private", "other", "revoked")) with(Page()) {
            state = "normal"
            observer.refresh()
            advance(10)
            if (value == "revoked") motionAllowed = false else state = value
            advance(500)
            assertEquals(listOf(Sensitivity.NORMAL, null), camera)
            observer.stop()
        }
    }

    @Test fun detectLossAfterGraceWithoutIssuingPageCommands() = with(Page()) {
        observer.refresh()
        advance(100)
        assertEquals(1, ready)
        state = "offline"
        advance(3_800)
        state = "ready"
        advance(2_100)
        assertEquals(0, failures)
        state = "offline"
        advance(6_000)
        assertEquals(1, failures)
        assertTrue(scripts.all { it == DashboardSurface.STATUS })
        observer.stop()
    }

    @Test fun returnFromOfflineWaitsForTheSignedInFrontend() = with(Page()) {
        state = "starting"
        observer.refresh()
        advance(800)
        assertEquals(0, ready)
        state = "offline"
        advance(750)
        assertEquals(0, ready)
        state = "other"
        advance(600)
        assertEquals(1, ready)
        assertEquals(0, failures)
        observer.stop()
    }

    @Test fun serverRestartRetainsPortalOnTabletRetriesButDoesNotRewriteTheSavedDashboard() {
        for ((path, live) in listOf(
            "/" to "/smartqasa-portal/veranda?tab=lights#room",
            "/" to "/smartqasa-portal-extra",
            "/" to "/home/overview",
            "/lovelace/custom" to "/smartqasa-portal",
            "/smartqasa-portal/kitchen" to "/smartqasa-portal",
        )) {
            val saved = checkNotNull(home.withPath(path))
            val store = SettingsStore(app)
            store.save(Configuration(saved, DisplayMode(kiosk = Product.kiosk)))
            val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
            try {
                val browser = controller.get().findViewById<ViewGroup>(R.id.browser)
                fun web() = browser.getChildAt(0) as WebView
                val first = web()
                first.loadUrl(home.origin + live)
                first.webViewClient.onPageFinished(first, home.origin + live)
                fun report(state: String) {
                    shadowOf(first).lastEvaluatedJavascriptCallback.onReceiveValue("\"$state\"")
                    advance(0)
                }
                report(if (live.startsWith("/smartqasa-portal/")) "ready" else "other")
                advance(2_000)
                repeat(7) {
                    if (it != 0) advance(500)
                    report("offline")
                }
                assertEquals(0, browser.childCount)
                advance(10_000)
                val expected = if (Product.kiosk && path == "/" && live.startsWith("/smartqasa-portal/"))
                    home.url else saved.url
                assertEquals(expected, web().url)
                // Core still isn't up. A failed retry must preserve the same destination.
                web().webViewClient.onPageStarted(web(), expected, null)
                advance(30_000)
                assertEquals(0, browser.childCount)
                advance(20_000)
                assertEquals(expected, web().url)
                assertEquals(saved.url, store.read()?.dashboard?.url)
            } finally {
                controller.pause().stop().destroy()
            }
        }
    }

    @Test fun coldOfflineRecoveryIsLocalAndSettingsStillRequireTheKioskPin() {
        shadowOf(app.getSystemService(ConnectivityManager::class.java)).setActiveNetworkInfo(null)
        SettingsStore(app).save(Configuration(home, DisplayMode(kiosk = true)))
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        activity.testPin()
        // setup() can already advance the virtual clock through the 1,270 ms tablet splash.
        // Check before the 1,600 ms offline deadline and again after it.
        advance(200)
        assertNull(activity.findViewById<View>(R.id.offlinePanel))
        advance(1_600)
        val panel = assertNotNull(activity.findViewById<View>(R.id.offlinePanel))
        assertTrue(panel.isShown)
        assertEquals(0, activity.findViewById<ViewGroup>(R.id.browser).childCount)
        activity.findViewById<View>(R.id.offlineRetry).performClick()
        assertTrue(panel.isShown)
        activity.findViewById<View>(R.id.offlineSettings).performClick()
        assertNotNull(ShadowDialog.getLatestDialog().findViewById<View>(R.id.kiosk_pin))
        controller.pause().stop().destroy()
    }

    @Test fun phoneRetriesAreSerializedAndLoginFailuresStayActionable() {
        SettingsStore(app).save(Configuration(home, DisplayMode()))
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        fun web() = activity.findViewById<ViewGroup>(R.id.browser).getChildAt(0) as WebView
        val first = web()
        advance(9_100)
        val retry = activity.findViewById<View>(R.id.offlineRetry)
        assertTrue(retry.isShown)
        assertFalse(retry.isEnabled)
        retry.performClick()
        assertTrue(first === web())
        advance(21_000)
        assertTrue(retry.isEnabled)
        retry.performClick()
        assertFalse(retry.isEnabled)
        val next = web()
        assertTrue(next !== first)
        advance(10_100)
        assertTrue(next === web())
        controller.pause().stop().destroy()
        SettingsStore(app).save(Configuration(home, DisplayMode(), credential = ""))
        val again = Robolectric.buildActivity(MainActivity::class.java).setup()
        advance(12_000)
        assertTrue(again.get().findViewById<View>(R.id.problemDetails).isShown)
        assertNull(again.get().findViewById<View>(R.id.offlinePanel))
        again.pause().stop().destroy()
    }
}
