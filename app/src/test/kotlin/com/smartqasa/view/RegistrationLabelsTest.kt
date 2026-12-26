package com.smartqasa.view

import android.content.Context
import android.os.Build
import android.provider.Settings
import com.smartqasa.view.connection.Grant
import com.smartqasa.view.connection.HomeAssistant
import com.smartqasa.view.connection.RegistrationLabels
import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.core.DisplayMode
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37])
class RegistrationLabelsTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val home = Configuration(checkNotNull(Dashboard.forSetup("http://lab.local:8123/portal")),
        DisplayMode(kiosk = Product.kiosk), "sealed", installId = "fixture")
    private fun grant(name: String?) = Grant("test-access", "test-refresh", 300, serverName = name)

    @Test fun loginUsesTheExistingConfigResponseAndIgnoresInvalidLocationNames() {
        MockWebServer().use { server ->
            server.start()
            val site = checkNotNull(Dashboard.forSetup("http://127.0.0.1:" + server.port))
            val api = HomeAssistant(site) {}
            fun login(value: String): Grant {
                server.enqueue(MockResponse.Builder().body(
                    """{"access_token":"a","refresh_token":"r","expires_in":300}""").build())
                server.enqueue(MockResponse.Builder().body(
                    """{"version":"test","components":["smartqasa_view"],"location_name":$value}""").build())
                return api.authorize("fixture")
            }
            val result = login("\"  Demo\\nHome  \"")
            assertEquals("Demo Home", result.serverName)
            assertFalse(result.dashboardOnly)
            assertNull(login("null").serverName)
            assertNull(login("123").serverName)
            assertEquals(6, server.requestCount)
        }
    }

    @Test @Config(sdk = [31, 37])
    fun reauthenticationAndNetworkEditsPreserveTheRegistrationNameAndNeverStoreSecrets() {
        val labels = RegistrationLabels(app)
        labels.save(home, grant("  Demo Home "), "  Office\r\nDevice  ")
        val updated = home.copy(credential = "replacement", network = "wifi:Test")
        labels.save(updated, grant("Renamed home"), null)
        labels.save(updated, null, "  ")
        assertEquals(RegistrationLabels.Names("Renamed home", "Office Device"), RegistrationLabels(app).read(updated))
        val persisted = app.getSharedPreferences("view", Context.MODE_PRIVATE).all.toString()
        assertFalse("test-access" in persisted || "test-refresh" in persisted || "replacement" in persisted)
        assertNull(SettingsStore(app).read())
    }

    @Test fun anotherHomeOrInstallationCannotInheritThePreviousLabels() {
        Settings.Global.putString(app.contentResolver, Settings.Global.DEVICE_NAME, "  Test Android  ")
        val labels = RegistrationLabels(app)
        val other = home.copy(dashboard = checkNotNull(Dashboard.forSetup("https://other.example.org")))
        val newer = home.copy(installId = "new")
        val fallback = RegistrationLabels.Names("lab.local", "Test Android")
        assertEquals(fallback, labels.read(home))
        labels.save(home, grant("First"), "Old name")
        assertEquals(RegistrationLabels.Names("other.example.org", "Test Android"), labels.read(other))
        assertEquals(fallback, labels.read(newer))
        labels.save(newer, grant("Second"), "New name")
        assertEquals(fallback, labels.read(home))
        SettingsStore(app).revoke("new")
        assertEquals(fallback, labels.read(newer))
    }

    @Test fun labelsAreBoundedAndResetRemovesThem() {
        Settings.Global.putString(app.contentResolver, Settings.Global.DEVICE_NAME, "")
        val labels = RegistrationLabels(app)
        val prefix = "A".repeat(59)
        labels.save(home, grant(prefix + "📱"), "B".repeat(100))
        assertEquals(RegistrationLabels.Names(prefix, "B".repeat(60)), labels.read(home))
        app.getSharedPreferences("view", Context.MODE_PRIVATE).edit().clear().apply()
        assertEquals(RegistrationLabels.Names("lab.local", Build.MODEL.take(60)), labels.read(home))
    }
}
