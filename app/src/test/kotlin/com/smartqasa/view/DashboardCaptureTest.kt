package com.smartqasa.view

import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.webkit.ValueCallback
import android.webkit.WebView
import com.smartqasa.view.connection.ChannelIO
import com.smartqasa.view.connection.Session
import com.smartqasa.view.connection.ViewProtocol
import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.core.DisplayMode
import com.smartqasa.view.mobile.CaptureRequest
import com.smartqasa.view.mobile.DashboardCapture
import com.smartqasa.view.mobile.Delivery
import com.smartqasa.view.mobile.Destination
import com.smartqasa.view.mobile.PushChannel
import com.smartqasa.view.mobile.ViewClient
import com.smartqasa.view.mobile.destination
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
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
import org.robolectric.annotation.GraphicsMode
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31, 37])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DashboardCaptureTest {
    private val site = checkNotNull(Dashboard.forSetup("https://home.example.org/smartqasa-portal/room"))
    private val saved = Configuration(site, DisplayMode(kiosk = true), "session",
        installId = "tablet", reports = true, capture = true)

    // Real WebView bounds and visibility with deterministic renderer replies. The companion
    // browser test exercises the actual JavaScript against nested shadow roots.
    private inner class Page(host: MainActivity) : WebView(host) {
        var address = site.url
        var editing = false
        var ready: () -> Boolean = { true }
        var draws = 0
        override fun getUrl() = address
        override fun getProgress() = 100
        override fun onCheckIsTextEditor() = editing
        override fun evaluateJavascript(script: String, callback: ValueCallback<String>?) {
            assertTrue(script.contains("smartqasa-portal"))
            callback?.onReceiveValue(ready().toString())
        }
        override fun onDraw(canvas: Canvas) {
            draws++
            canvas.drawColor(Color.BLUE)
        }
    }

    private fun onDashboard(test: suspend (MainActivity, Page, DashboardCapture) -> Unit) {
        assumeTrue(Product.kiosk)
        val app = RuntimeEnvironment.getApplication()
        if (Build.VERSION.SDK_INT < 33)
            shadowOf(app).grantPermissions(app.packageName + ".DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
        val store = SettingsStore(app)
        // No real delivery worker, credentials or network requests in this fixture.
        store.save(saved.copy(credential = null, installId = null))
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup().windowFocusChanged(true)
        val activity = controller.get()
        try {
            val page = Page(activity)
            val browser = activity.findViewById<ViewGroup>(R.id.browser)
            browser.removeAllViews()
            browser.addView(page, 256, 144)
            activity.findViewById<View>(R.id.loading).visibility = View.GONE
            // ShadowWebView has no Chromium provider to apply the frame on layout.
            page.right = 256
            page.bottom = 144
            store.save(saved)
            ReflectionHelpers.setField(activity, "config", saved)
            ReflectionHelpers.setField(activity, "web", page)
            ReflectionHelpers.setStaticField(Delivery::class.java, "connected", true)
            val capture = ReflectionHelpers.getField<DashboardCapture>(activity, "capture")
            assertEquals(256, page.width)
            assertNotNull(capture.visible())
            runBlocking { test(activity, page, capture) }
        } finally {
            ReflectionHelpers.setStaticField(Delivery::class.java, "connected", false)
            controller.pause().stop().destroy()
        }
    }

    @Test fun confirmedRequestReturnsOneBoundedDashboardJpegAfterBothRendererChecks() = onDashboard { host, page, _ ->
        val id = "c".repeat(32)
        val receipt = "d".repeat(32)
        val frames = mutableListOf<ByteArray>()
        val wire = object : ChannelIO {
            val packets = ArrayDeque<JSONObject>()
            override suspend fun read() = packets.removeFirst()
            override fun send(message: JSONObject) {
                assertEquals(receipt, message.getString("confirm_id"))
                val reply = JSONObject().put("type", "result").put("id", message.getInt("id")).put("success", true)
                when (message.getString("type")) {
                    "smartqasa_view/v1/confirm" -> Unit
                    "smartqasa_view/v1/capture_claim" -> {
                        assertEquals(id, message.getString("request_id"))
                        reply.put("result", JSONObject().put("request_id", id).put("handler_id", 7))
                    }
                    else -> error("Unexpected message")
                }
                packets.add(reply)
            }
            override fun binary(data: ByteArray) { frames.add(data) }
            override fun close() = Unit
        }
        val protocol = ViewProtocol(wire)
        ReflectionHelpers.setField(protocol, "subscription", 2)
        ReflectionHelpers.setField(protocol, "sequence", 2)
        val push = PushChannel(protocol)
        val data = JSONObject().put("request_id", id).put("issued_at", Instant.now().epochSecond)
        val request = JSONObject().put("kind", "command").put("message", CaptureRequest.MESSAGE)
            .put("hass_confirm_id", receipt).put("data", data)
        wire.packets.add(JSONObject().put("type", "event").put("id", 2).put("event", request))
        val event = push.nextConfirmed()
        assertEquals(Destination.CAPTURE, saved.destination(event, true, false, false))
        var checks = 0
        page.ready = { checks++; true }
        val client = ReflectionHelpers.callInstanceMethod<ViewClient>(host, "getClient")
        client.capture(event, saved, Session.forDelivery(client.routes, saved, site) {}, push)
        assertEquals(2, checks)
        val frame = frames.single()
        assertContentEquals(byteArrayOf(7) + id.toByteArray(), frame.copyOfRange(0, 33))
        assertTrue(frame.size - 33 in 1..CaptureRequest.MAX_BYTES)
        val image = assertNotNull(BitmapFactory.decodeByteArray(frame, 33, frame.size - 33))
        assertEquals(256, image.width)
        assertEquals(144, image.height)
        assertTrue(Color.blue(image.getPixel(128, 72)) > 240)
        image.recycle()
    }

    @Test fun rendererFailureOrNavigationNeverReturnsPixels() = onDashboard { host, page, capture ->
        val target = assertNotNull(capture.visible())
        val before = page.draws
        page.ready = { false }
        assertNull(capture.render(target) { true })
        assertEquals(before, page.draws)
        var calls = 0
        page.ready = { ++calls == 1 }
        assertNull(capture.render(target) { true })
        assertEquals(2, calls)
        page.ready = { true }
        assertNull(capture.render(target) { false })
        page.editing = true
        assertNull(capture.visible())
        page.editing = false
        page.address = "https://other.example.org/smartqasa-portal"
        assertNull(capture.visible())
        page.address = site.url
        host.onUserInteraction()
        assertNull(capture.render(target) { true })
        host.unlockSettings()
        assertNull(capture.visible())
    }
}
