package com.smartqasa.view

import android.content.Intent
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.webkit.WebView
import androidx.test.platform.app.InstrumentationRegistry
import com.smartqasa.view.core.DisplayMode
import com.smartqasa.view.databinding.ActivityMainBinding
import com.smartqasa.view.kiosk.KioskController
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

/** Run on a fresh test profile. No credentials, configured home or external resources. */
class SettingsEdgeTest {
    @Test fun dragAreaHandleAndOpenViewFromOppositeEdges() {
        val runner = InstrumentationRegistry.getInstrumentation()
        val context = runner.targetContext
        assumeTrue(SettingsStore(context).unconfigured)
        val activity = runner.startActivitySync(Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        val settings = AtomicInteger()
        val back = AtomicInteger()
        lateinit var browser: WebView
        lateinit var root: SettingsSwipeLayout
        val origin = IntArray(2)
        var width = 0
        var height = 0
        var title: String? = null
        try {
            runner.runOnMainSync {
                val ui = ActivityMainBinding.inflate(activity.layoutInflater)
                root = ui.root
                activity.fitScreen(root)
                root.portal = true
                root.openSettings = { settings.incrementAndGet() }
                root.handleBack(activity, { true }) {
                    if (it) settings.incrementAndGet() else back.incrementAndGet()
                }
                KioskController(activity.window).apply(DisplayMode(kiosk = true))
                browser = WebView(activity)
                ui.browser.addView(browser)
                ui.problem.visibility = android.view.View.GONE
                ui.loading.visibility = android.view.View.GONE
                browser.settings.blockNetworkLoads = true
                @Suppress("SetJavaScriptEnabled")
                browser.settings.javaScriptEnabled = true
                // Portal's 44 × 96 handle takes pointer capture and abandons a cancelled drag.
                browser.loadData("""
                    <meta name="viewport" content="width=device-width,initial-scale=1">
                    <title>ready</title>
                    <button style="position:fixed;left:0;top:50%;transform:translateY(-50%);
                        width:44px;height:96px;touch-action:none"
                        onpointerdown="this.setPointerCapture(event.pointerId);document.title='drag'"
                        onpointercancel="document.title='cancel'"
                        onpointerup="if (event.clientX > 80) document.title='area'">Area</button>
                """.trimIndent(), "text/html", "UTF-8")
            }
            fun read() = runner.runOnMainSync {
                browser.getLocationOnScreen(origin)
                width = browser.width
                height = browser.height
                title = browser.title
            }
            val timeout = SystemClock.uptimeMillis() + 6000
            while (title != "ready" && SystemClock.uptimeMillis() < timeout) {
                SystemClock.sleep(100)
                read()
            }
            assertEquals("ready", title)
            SystemClock.sleep(1200)
            read()
            fun swipe(right: Boolean, fraction: Float) {
                val down = SystemClock.uptimeMillis()
                for (i in 0..12) {
                    val action = when (i) {
                        0 -> MotionEvent.ACTION_DOWN
                        12 -> MotionEvent.ACTION_UP
                        else -> MotionEvent.ACTION_MOVE
                    }
                    val offset = 3 + width * i / 30f
                    val x = origin[0] + if (right) width - offset else offset
                    val y = origin[1] + height * fraction
                    val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0)
                    event.source = InputDevice.SOURCE_TOUCHSCREEN
                    try { assertTrue(runner.uiAutomation.injectInputEvent(event, true)) }
                    finally { event.recycle() }
                    SystemClock.sleep(17)
                }
                SystemClock.sleep(550)
                read()
            }
            swipe(false, .5f)
            assertEquals("Area drag must reach the WebView", "area", title)
            assertEquals(0, settings.get())
            assertEquals(0, back.get())
            swipe(false, .25f)
            assertEquals("Left Android Back must never open View", 0, settings.get())
            swipe(true, .5f)
            assertEquals("Middle right edge", 1, settings.get())
            swipe(true, .25f)
            assertEquals("Upper right edge", 2, settings.get())
        } finally {
            runner.runOnMainSync {
                if (activity.isFinishing) return@runOnMainSync
                activity.finishAndRemoveTask()
            }
        }
    }
}
