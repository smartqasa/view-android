package com.smartqasa.view

import android.os.Build
import android.webkit.CookieManager
import androidx.test.platform.app.InstrumentationRegistry
import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.core.DisplayMode
import com.smartqasa.view.mobile.Command
import com.smartqasa.view.mobile.Gate
import com.smartqasa.view.mobile.ManagedDevice
import com.smartqasa.view.updates.GitHub
import com.smartqasa.view.updates.Release
import com.smartqasa.view.updates.ReleaseSource
import com.smartqasa.view.updates.Trigger
import com.smartqasa.view.updates.UpdateLog
import com.smartqasa.view.updates.Updates
import com.smartqasa.view.updates.copyVerified
import java.io.File
import java.time.Instant
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Explicit disposable emulator tests only. The instrumentation APK is never part of View. */
class ManagedUpdateTest {
    private val args = InstrumentationRegistry.getArguments()
    private val app = InstrumentationRegistry.getInstrumentation().targetContext
    private val origin = "http://127.0.0.1:18484/"
    private fun guard(mode: String) {
        assumeTrue(args.getString("updateLab") == mode)
        check(BuildConfig.DEBUG && Build.HARDWARE == "ranchu" && ManagedDevice(app).isOwner())
    }

    @Test fun installFixture() {
        guard("install")
        val store = SettingsStore(app)
        check(store.read() == null)
        val site = checkNotNull(Dashboard.forSetup(origin))
        val config = Configuration(site, DisplayMode(kiosk = true, brightness = 43),
            remoteUpdates = true, beta = true)
        val fixture = File(app.filesDir, "next.apk")
        check(fixture.isFile)
        val release = Release(checkNotNull(args.getString("version")), BuildConfig.VERSION_CODE + 1,
            fixture.length(), checkNotNull(args.getString("digest")))
        val now = Instant.now().epochSecond
        val event = JSONObject().put("message", "view_maintenance").put("data", JSONObject()
            .put("command", "update_view").put("issued_at", now).put("request_id", "fixture_$now"))
        val gate = Gate(app.getSharedPreferences("maintenance", 0))
        assertEquals(Command.UPDATE_VIEW, gate.accept(event, now, config)?.command)
        store.save(config)
        app.getSharedPreferences("view", 0).edit().putBoolean("fixture", true).commit()
        CookieManager.getInstance().apply {
            setCookie(origin, "test_session=kept")
            flush()
        }
        val source = object : ReleaseSource {
            override fun latest(beta: Boolean): Release {
                check(beta)
                return release
            }
            override fun download(release: Release, file: File, progress: (Int) -> Unit) {
                fixture.inputStream().use { input ->
                    file.outputStream().use { copyVerified(input, it, release, progress) }
                }
            }
        }
        runBlocking { Updates.run(app, config, Trigger.INSTALL, remote = true, source = source) }
        assertTrue(UpdateLog(app).pending >= 0)
    }

    @Test fun afterReplacement() {
        guard("verify")
        val config = checkNotNull(SettingsStore(app).read())
        assertEquals(origin, config.dashboard.url)
        assertTrue(config.display.kiosk && config.remoteUpdates && config.beta)
        assertEquals(43, config.display.brightness)
        assertTrue(CookieManager.getInstance().getCookie(origin)?.contains("test_session=kept") == true)
        val log = UpdateLog(app)
        assertEquals(-1, log.pending)
        assertEquals("Installed " + args.getString("version"), log.report(config).status)
    }

    @Test fun publishedIndex() {
        guard("index")
        val current = checkNotNull(GitHub.latest(true))
        assertEquals(args.getString("version"), current.name)
        assertTrue(current.url.startsWith("https://github.com/smartqasa/view-android/releases/download/"))
        val output = File(app.cacheDir, "test-download.apk")
        try {
            GitHub.download(current, output) {}
            assertEquals(current.bytes, output.length())
            assertEquals(args.getString("digest"), current.sha256)
        } finally {
            output.delete()
        }
    }
}
