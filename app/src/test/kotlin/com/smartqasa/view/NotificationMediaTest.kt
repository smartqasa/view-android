package com.smartqasa.view

import android.app.NotificationManager
import android.graphics.Bitmap
import android.media.AudioAttributes
import android.os.Looper
import android.speech.tts.TextToSpeech
import com.smartqasa.view.connection.Session
import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.core.DisplayMode
import com.smartqasa.view.mobile.AlertOptions
import com.smartqasa.view.mobile.NotificationMedia
import com.smartqasa.view.mobile.NotificationSpeech
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okio.Buffer
import org.json.JSONObject
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowTextToSpeech

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31])
class NotificationMediaTest {
    private val site = checkNotNull(Dashboard.forSetup("https://ha.example.org/dashboard/room"))
    private val home = Configuration(site, DisplayMode(kiosk = Product.kiosk), "fixture", installId = "test")
    private val camera = "/api/camera_proxy/camera.front_door"

    @Test fun attachmentPathsStayOnTheSelectedHomeAndSupportedRoutes() {
        for (path in listOf(camera, "/api/image_proxy/image.front", "/media/local/door%20bell.jpeg",
            "/local/photo.png?version=2")) {
            assertEquals(site.origin + path, NotificationMedia.resolve(site, path)?.url)
            assertEquals(site.origin + path, NotificationMedia.resolve(site, site.origin + path)?.url)
        }
        for (path in listOf("//remote.example/local/test.jpg", "https://remote.example$camera",
            "https://ha.example.org:9000$camera", "https://person@ha.example.org$camera", "file:///local/file",
            "/auth/token", "/api/states", "/local/../auth", "/local/%2e%2e/auth", "/local/%252e%252e",
            "/media/local/%2Fetc", "/local/back%5cslash", "/local/test.jpg#fragment", "/local//x",
            "/api/camera_proxy/invalid", "/local/" + "a".repeat(2048))) {
            assertNull(NotificationMedia.resolve(site, path), path)
        }
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun snapshotsDownsampleWithoutRedirectsAndPublicFilesReceiveNoToken() {
        MockWebServer().use { server ->
            server.start()
            val local = checkNotNull(Dashboard.forSetup("http://127.0.0.1:" + server.port))
            var valid = true
            val session = Session.guarded(home.copy(dashboard = local), local) { check(valid) }
            val png = Buffer()
            val source = Bitmap.createBitmap(2048, 512, Bitmap.Config.ARGB_8888)
            assertTrue(source.compress(Bitmap.CompressFormat.PNG, 100, png.outputStream()))
            source.recycle()
            server.enqueue(MockResponse.Builder().body(png).build())
            val image = assertNotNull(NotificationMedia.fetch(session, camera, null) { "fixture" })
            assertEquals(1024, image.width)
            assertEquals(256, image.height)
            image.recycle()
            assertEquals("Bearer fixture", server.takeRequest().headers["Authorization"])
            server.enqueue(MockResponse.Builder().code(302).addHeader("Location", local.origin + camera).build())
            server.enqueue(MockResponse.Builder().body("not a picture").build())
            assertNull(NotificationMedia.fetch(session, "/local/public.jpeg", null) { error("no credentials") })
            assertEquals(2, server.requestCount)
            assertNull(server.takeRequest().headers["Authorization"])
            assertNull(NotificationMedia.fetch(session, "/media/local/invalid.png", null) { "auth" })
            assertEquals("Bearer auth", server.takeRequest().headers["Authorization"])
            server.enqueue(MockResponse.Builder().body("x").setHeader("Content-Length", "10485761").build())
            assertNull(NotificationMedia.fetch(session, camera, null) { "auth" })
            assertFailsWith<IllegalStateException> {
                NotificationMedia.fetch(session, camera, null) { valid = false; "stale" }
            }
            assertEquals(4, server.requestCount)
        }
    }

    @Test fun speechStreamSelectionCannotForceSystemVolume() {
        val data = JSONObject().put("tts_text", "Test")
        fun parse() = NotificationSpeech.Announcement.parse(data)
        assertEquals(AudioAttributes.USAGE_MEDIA, parse()?.usage)
        data.put("media_stream", "alarm_stream")
        assertEquals(AudioAttributes.USAGE_ALARM, parse()?.usage)
        data.put("media_stream", "alarm_stream_max")
        assertNull(parse())
        data.put("media_stream", "music_stream").put("tts_text", " ")
        assertNull(parse())
        data.put("tts_text", "x".repeat(4001))
        assertNull(parse())
    }

    @Test fun speechRequiresConsentAtAdmissionAndAgainAfterInitialization() {
        val app = RuntimeEnvironment.getApplication()
        val options = AlertOptions(app)
        val data = JSONObject().put("tts_text", "Doorbell")
        SettingsStore(app).save(home)
        shadowOf(app.getSystemService(NotificationManager::class.java)).setNotificationsEnabled(true)
        val speech = NotificationSpeech(app)
        options.set(home, "messages", true)
        assertFalse(speech.speak(data))
        options.set(home, "speech", true)
        repeat(4) { assertTrue(speech.speak(data)) }
        assertFalse(speech.speak(data))
        val voice = shadowOf(ShadowTextToSpeech.getLastTextToSpeechInstance())
        options.set(home, "speech", false)
        voice.onInitListener.onInit(TextToSpeech.SUCCESS)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(voice.isShutdown)
        assertNull(voice.lastSpokenText)
        options.set(home, "speech", true)
        assertTrue(speech.speak(data.put("tts_text", "A new message")))
        val fresh = shadowOf(ShadowTextToSpeech.getLastTextToSpeechInstance())
        voice.onInitListener.onInit(TextToSpeech.SUCCESS)
        fresh.onInitListener.onInit(TextToSpeech.SUCCESS)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("A new message", fresh.lastSpokenText)
        speech.close()
        assertTrue(fresh.isShutdown)
    }
}
