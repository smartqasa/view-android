package com.smartqasa.view

import android.app.KeyguardManager
import android.app.NotificationManager
import android.media.AudioManager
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
import com.smartqasa.view.kiosk.PortalVolume
import com.smartqasa.view.kiosk.PortalClock
import com.smartqasa.view.kiosk.Levels
import com.smartqasa.view.kiosk.Sound
import com.smartqasa.view.mobile.Delivery
import com.smartqasa.view.mobile.Status
import com.smartqasa.view.mobile.ViewClient
import java.time.Instant
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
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
    private val site = checkNotNull(Dashboard.forSetup("https://home.example.org/smartqasa-portal/kitchen"))
    private val home = Configuration(site, DisplayMode(kiosk = true), "fixture",
        installId = "tablet", remoteDisplay = true, reports = true)

    private inner class Page(host: MainActivity) : WebView(host) {
        val screen = ReflectionHelpers.getField<KioskScreen>(host, "screen")
        var address = site.url
        var answer: String? = "active"
        var delayed: ValueCallback<String>? = null
        var volumeProof: String? = "true"
        var volumeCallback: ValueCallback<String>? = null
        var clockProof: String? = "true"
        val clockCallbacks = mutableListOf<ValueCallback<String>>()
        var requests = 0
        override fun getUrl() = address
        override fun evaluateJavascript(script: String, callback: ValueCallback<String>?) {
            when (script) {
                DashboardSurface.STATUS -> {
                    if (answer == null) delayed = callback
                    else callback?.onReceiveValue(answer?.takeIf { it.startsWith("{") } ?: "\"$answer\"")
                }
                DashboardSurface.audioProof(site.origin, clock = false) -> {
                    if (volumeProof == null) volumeCallback = callback
                    else callback?.onReceiveValue(volumeProof)
                }
                DashboardSurface.audioProof(site.origin, clock = true) -> {
                    if (clockProof == null) clockCallbacks += checkNotNull(callback)
                    else callback?.onReceiveValue(clockProof)
                }
                DashboardSurface.dashboardEvent(site.origin) -> {
                    assertFalse(screen.covered)
                    requests++
                }
                else -> assertFalse("smartqasa-view-motion-v1" in script)
            }
        }
    }

    private fun dashboard(allProducts: Boolean = false, checks: MainActivity.(Page, DashboardSurface) -> Unit) {
        assumeTrue(Product.kiosk || allProducts)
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

    private fun MainActivity.send(action: String, value: Int? = null) {
        val client = ReflectionHelpers.callInstanceMethod<ViewClient>(this, "getClient")
        val session = Session.forDelivery(client.routes, home, site) {}
        val packet = JSONObject().put("kind", "command").put("message", "view_maintenance")
            .put("data", JSONObject().put("command", action).put("request_id", "display_$action")
                .put("value", value).put("issued_at", Instant.now().epochSecond))
        runBlocking { client.handle(packet, home, session, negotiated = true) }
    }

    private class Player : PortalClock {
        var active: PortalClock.Play? = null
        var plays = 0
        override fun play(token: String, kind: String, volume: Int): Boolean {
            plays++
            active = PortalClock.Play(token, kind, volume)
            return true
        }
        override fun stop(token: String?) {
            if (token == null || token == active?.token) active = null
        }
    }

    @Test fun authenticatedClockUsesTheSaverAndReleasesOnNavigationPauseOrLostTrust() =
        dashboard(allProducts = true) { view, observer ->
            val player = Player()
            ReflectionHelpers.setField(observer, "clockPlayer", player)
            ReflectionHelpers.setField(this, "config", home.copy(remoteDisplay = false, remoteAudio = false,
                reports = false, installId = null))
            val timer = PortalClock.Play("one", "timer", 45)
            observer.clock(timer) { assertEquals(Product.kiosk, it) }
            if (!Product.kiosk) {
                assertEquals(0, player.plays)
                return@dashboard
            }
            assertTrue(observer.engaged)
            assertEquals(timer, player.active)
            observer.clock(timer.copy(volume = 71)) { assertTrue(it) }
            assertEquals(71, player.active?.volume)
            observer.clock(PortalClock.Stop("other")) { assertFalse(it) }
            assertEquals(71, player.active?.volume)
            observer.routeChanged(site.origin + "/profile")
            assertNull(player.active)
            observer.clock(timer) { assertTrue(it) }
            observer.stop()
            assertNull(player.active)
            observer.resume()
            observer.clock(timer) { assertTrue(it) }
            ReflectionHelpers.setField(this, "authenticatedPage", null)
            observer.refresh()
            assertNull(player.active)
            observer.clock(timer) { assertFalse(it) }
            assertNull(player.active)
        }

    @Test fun matchingStopOrNewPlayInvalidatesAnOlderClockProof() = dashboard { view, observer ->
        val player = Player()
        ReflectionHelpers.setField(observer, "clockPlayer", player)
        val first = PortalClock.Play("one", "timer", 55)
        val next = PortalClock.Play("two", "alarm", 92)
        val replies = mutableListOf<Boolean>()
        view.clockProof = null
        observer.clock(first) { replies += it }
        observer.clock(PortalClock.Stop("one")) { replies += it }
        view.clockCallbacks.removeFirst().onReceiveValue("true")
        assertEquals(listOf(true, false), replies)
        assertEquals(0, player.plays)
        observer.clock(first) { replies += it }
        observer.clock(next) { replies += it }
        view.clockCallbacks.removeLast().onReceiveValue("true")
        view.clockCallbacks.removeFirst().onReceiveValue("true")
        assertEquals(next, player.active)
        assertEquals(1, player.plays)
        observer.clock(PortalClock.Stop("two")) { assertTrue(it) }
        assertNull(player.active)
        view.clockProof = "false"
        observer.clock(next) { assertFalse(it) }
        assertNull(player.active)
    }

    private fun DashboardSurface.volume(action: PortalVolume, levels: Levels): JSONObject? {
        var called = false
        var result: JSONObject? = null
        volume(action, levels) { called = true; result = it }
        assertTrue(called)
        return result
    }

    @Test fun onlyTheKioskEditionsExposeLiveLocalVolumeWithoutRemoteOrCameraPermissions() =
        dashboard(allProducts = true) { view, observer ->
            val levels = Levels(this)
            ReflectionHelpers.setField(this, "config", home.copy(remoteDisplay = false, remoteAudio = false,
                reports = false, installId = null))
            assertNull(observer.volume(PortalVolume.Read, levels)) // Saver active.
            view.answer = "+ready"
            observer.refresh()
            val read = observer.volume(PortalVolume.Read, levels)
            val media = PortalVolume.SetLevel(Sound.MEDIA, 42)
            if (!Product.kiosk) {
                assertNull(read)
                assertNull(observer.volume(media, levels))
                return@dashboard
            }
            val channels = checkNotNull(read).getJSONArray("channels")
            assertEquals(listOf("media", "notification", "alarm", "system"),
                (0 until channels.length()).map { channels.getJSONObject(it).getString("channel") })
            val result = checkNotNull(observer.volume(media, levels)).getJSONArray("channels").getJSONObject(0)
            val actual = checkNotNull(levels.read(Sound.MEDIA))
            assertEquals(actual.index(42), actual.current)
            assertEquals(actual.current, result.getInt("current"))
            assertEquals(actual.minimum, result.getInt("minimum"))
            assertEquals(actual.maximum, result.getInt("maximum"))
            assertEquals(false, result.getBoolean("restricted"))
            for (mute in listOf(true, false)) {
                val changed = checkNotNull(observer.volume(PortalVolume.SetMute(Sound.MEDIA, mute), levels))
                assertEquals(mute, changed.getJSONArray("channels").getJSONObject(0).getBoolean("muted"))
                assertEquals(mute, levels.muted(Sound.MEDIA))
            }
            getSystemService(AudioManager::class.java).setStreamVolume(AudioManager.STREAM_MUSIC, 2, 0)
            val after = checkNotNull(observer.volume(PortalVolume.Read, levels))
            assertEquals(2, after.getJSONArray("channels").getJSONObject(0).getInt("current"))
            val policy = getSystemService(NotificationManager::class.java)
            shadowOf(policy).setNotificationPolicyAccessGranted(true)
            policy.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_PRIORITY)
            val restricted = checkNotNull(observer.volume(PortalVolume.Read, levels))
            assertTrue(restricted.getJSONArray("channels").getJSONObject(1).getBoolean("restricted"))
            assertTrue(restricted.getJSONArray("channels").getJSONObject(3).getBoolean("restricted"))
            assertNull(observer.volume(PortalVolume.SetLevel(Sound.NOTIFICATION, 10), levels))
            assertNull(observer.volume(PortalVolume.SetMute(Sound.SYSTEM, true), levels))
            assertNull(observer.volume(PortalVolume.SetLevel(Sound.RING, 10), levels))
        }

    @Test fun volumeRejectsUnauthenticatedPagesBlankCoversAndLateNavigation() = dashboard { view, observer ->
        val levels = Levels(this)
        val before = levels.read(Sound.ALARM)
        val action = PortalVolume.SetLevel(Sound.ALARM, if (before?.current == 0) 100 else 0)
        view.answer = "community"
        observer.refresh()
        view.volumeProof = "false"
        assertNull(observer.volume(action, levels))
        view.volumeProof = "true"
        view.screen.blank()
        assertNull(observer.volume(action, levels))
        view.screen.wake()
        ReflectionHelpers.setField(this, "authenticatedPage", null)
        assertNull(observer.volume(action, levels))
        ReflectionHelpers.setField(this, "authenticatedPage", view)
        view.volumeProof = null
        var replied = false
        observer.volume(action, levels) { assertNull(it); replied = true }
        view.address = site.origin + "/profile"
        checkNotNull(view.volumeCallback).onReceiveValue("true")
        assertTrue(replied)
        assertEquals(before, levels.read(Sound.ALARM))
    }

    @Test @Config(qualifiers = "sw411dp-w891dp-h411dp-land")
    fun viewEditionDeterminesBrightnessSupportEvenOnANarrowScreen() = dashboard(allProducts = true) { view, observer ->
        for (state in listOf("ready", "active")) {
            view.answer = """{"state":"$state","phase":"Morning","level":75,"saver":8}"""
            observer.refresh()
            val level = if (!Product.kiosk) -1f else if (state == "active") 0.08f else 0.75f
            assertEquals(level, window.attributes.screenBrightness)
        }
    }

    @Test @Config(qualifiers = "sw720dp-w1024dp-h720dp-land")
    fun trustedPortalSetsOnlyThisWindowAndManualSystemSurvivesTheSaver() = dashboard { view, observer ->
        val saved = SettingsStore(this)
        val client = ReflectionHelpers.callInstanceMethod<ViewClient>(this, "getClient")
        val reported = ReflectionHelpers.getField<() -> Int>(client, "dashboardBrightness")
        fun phase(name: String, value: Int, state: String = "ready") {
            view.answer = """{"state":"$state","phase":"$name","level":$value,"saver":8}"""
            observer.refresh()
        }
        phase("Morning", 75)
        assertEquals(0.75f, window.attributes.screenBrightness)
        assertEquals(0, saved.read()?.display?.brightness)
        assertEquals(75, reported())
        assertEquals(75, Status.read(this, home, "Dashboard", brightness = reported()).fields().getInt("brightness"))
        assertFalse(Status.read(this, home.copy(remoteDisplay = false), "Dashboard",
            brightness = reported()).fields().has("brightness"))
        // Zero is already the saved value. A remote System request still overrides Portal.
        send("brightness", 0)
        assertEquals(-1f, window.attributes.screenBrightness)
        phase("Morning", 75, "active")
        assertTrue(observer.engaged)
        assertEquals(0.08f, window.attributes.screenBrightness)
        assertEquals(0, reported())
        phase("Morning", 75)
        assertEquals(-1f, window.attributes.screenBrightness)
        observer.stop()
        observer.resume()
        assertEquals(-1f, window.attributes.screenBrightness)
        phase("Day", 100, "active")
        assertEquals(0.08f, window.attributes.screenBrightness)
        assertEquals(100, reported())
        phase("Day", 100)
        assertEquals(1f, window.attributes.screenBrightness)
        view.address = site.origin + "/profile"
        observer.refresh()
        assertEquals(-1f, window.attributes.screenBrightness)
        view.address = site.url
        phase("Day", 100)
        assertEquals(1f, window.attributes.screenBrightness)
        ReflectionHelpers.setField(this, "authenticatedPage", null)
        observer.refresh()
        assertEquals(-1f, window.attributes.screenBrightness)
    }

    @Test @Config(qualifiers = "sw600dp-w600dp-h960dp-port")
    fun brightnessRequiresLocalTrustWithoutRequiringRemoteDisplayOrCamera() = dashboard { view, observer ->
        ReflectionHelpers.setField(this, "config", home.copy(remoteDisplay = false, reports = false))
        view.answer = """{"state":"+community","phase":"Custom","level":27,"saver":null}"""
        observer.refresh()
        assertEquals(0.27f, window.attributes.screenBrightness)
        val lock = shadowOf(getSystemService(KeyguardManager::class.java))
        lock.setIsDeviceLocked(true)
        view.answer = """{"state":"ready","phase":"Day","level":100,"saver":null}"""
        observer.refresh()
        assertEquals(0.27f, window.attributes.screenBrightness)
        lock.setIsDeviceLocked(false)
        observer.refresh()
        assertEquals(1f, window.attributes.screenBrightness)
        view.answer = null
        observer.refresh()
        view.address = site.origin + "/lovelace"
        checkNotNull(view.delayed).onReceiveValue("""{"state":"ready","phase":"Day","level":20,"saver":null}""")
        assertEquals(-1f, window.attributes.screenBrightness)
        observer.stop()
    }

    @Test fun remoteDashboardIsNotMotionAndWaitsForPortalAfterBlank() = dashboard { view, observer ->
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

    @Test fun onlyTheApprovedCommandTargetsTheCurrentAuthenticatedPortal() = dashboard { view, observer ->
        view.screen.blank()
        view.screen.wake()
        assertEquals(0, view.requests)
        for (url in listOf(site.origin + "/profile", site.origin + "/smartqasa-portal-extra",
            "https://elsewhere.example.org/smartqasa-portal")) {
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
