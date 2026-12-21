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
    private val home = checkNotNull(Dashboard.forSetup("https://home.example.org/smartqasa-dash"))
    private val app get() = RuntimeEnvironment.getApplication()
    private fun advance(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(ms, TimeUnit.MILLISECONDS)

    private inner class Page : WebView(app) {
        var address = home.url
        var state = "ready"
        var permitted = true
        var want = true
        var revealed = false
        var ready = 0
        var settled = 0
        var failures = 0
        val scripts = mutableListOf<String>()
        var frame: VisualStateCallback? = null
        val observer = DashboardSurface(this, CoroutineScope(Dispatchers.Main.immediate), home,
            { permitted }, { want }, { revealed = it }, { settled++ }, { ready++ }, { failures++ })

        override fun getUrl() = address
        override fun evaluateJavascript(script: String, callback: ValueCallback<String>?) {
            scripts += script
            callback?.onReceiveValue(if (script == DashboardSurface.STATUS) "\"$state\"" else "null")
        }
        override fun postVisualStateCallback(id: Long, callback: VisualStateCallback) { frame = callback }
        fun draw() {
            val pending = checkNotNull(frame)
            frame = null
            pending.onComplete(0)
            advance(1)
        }
    }

    @Test fun onlyRevealAfterRenderAndKeepShieldUntilADismissedFrame() = with(Page()) {
        observer.refresh()
        advance(5)
        assertEquals(1, scripts.count { it == DashboardSurface.SHOW })
        assertFalse(revealed)
        state = "active"
        advance(120)
        assertFalse(revealed)
        draw()
        assertTrue(revealed)
        want = false
        observer.refresh()
        advance(120)
        assertFalse(revealed)
        assertTrue(observer.engaged)
        assertEquals(1, scripts.count { it == DashboardSurface.HIDE })
        state = "ready"
        advance(125)
        assertEquals(0, settled)
        draw()
        assertFalse(observer.engaged)
        assertEquals(1, settled)
        assertEquals(1, ready)
        observer.stop()
    }

    @Test fun neverRevealFromAReplacedDocumentOrDelayedCallback() {
        for (change in listOf("paused", "route", "url", "wake")) with(Page()) {
            observer.refresh()
            advance(5)
            state = "active"
            advance(130)
            when (change) {
                "paused" -> observer.stop()
                "route" -> permitted = false
                "url" -> address = "https://other.example.org/"
                "wake" -> want = false
            }
            draw()
            assertFalse(revealed)
            observer.stop()
        }
    }

    @Test fun resumeAfterAndroidDialogRearmsOfflineCheckWithoutDuplicatingIt() = with(Page()) {
        want = false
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

    @Test fun unavailableSaversStayNativeAndForeignDocumentsReceiveNothing() {
        with(Page()) {
            address = "https://other.example.org/"
            observer.refresh()
            advance(500)
            assertTrue(scripts.isEmpty())
            observer.stop()
        }
        for (initial in listOf("other", "ready")) with(Page()) {
            state = initial
            observer.refresh()
            advance(6_000)
            assertFalse(revealed)
            assertEquals(if (initial == "ready") 1 else 0, scripts.count { it == DashboardSurface.SHOW })
            assertEquals(0, failures)
            observer.stop()
        }
    }

    @Test fun detectLossAfterGraceWithoutEverStartingASaverOnPhone() = with(Page()) {
        want = false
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

    @Test fun undismissedOverlayNeverUnlocksThePage() = with(Page()) {
        observer.refresh()
        advance(5)
        state = "active"
        advance(120)
        draw()
        want = false
        observer.refresh()
        advance(4_000)
        assertEquals(1, failures)
        assertEquals(0, settled)
        assertFalse(revealed)
        observer.stop()
    }

    @Test fun coldOfflineRecoveryIsLocalAndSettingsStillRequireTheKioskPin() {
        shadowOf(app.getSystemService(ConnectivityManager::class.java)).setActiveNetworkInfo(null)
        SettingsStore(app).save(Configuration(home, DisplayMode(kiosk = true)))
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        activity.testPin()
        advance(500)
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
