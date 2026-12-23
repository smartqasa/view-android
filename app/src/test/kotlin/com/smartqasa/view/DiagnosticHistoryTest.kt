package com.smartqasa.view

import android.net.ConnectivityManager
import android.view.View
import android.widget.TextView
import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.core.DisplayMode
import com.smartqasa.view.mobile.ConnectionMode
import com.smartqasa.view.mobile.ConnectionPolicy
import com.smartqasa.view.mobile.DiagnosticHistory
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37])
class DiagnosticHistoryTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val home = Configuration(checkNotNull(Dashboard.forSetup("https://example.org/dashboard")),
        DisplayMode(Product.kiosk), "sealedCredential", installId = "fixture-secret", reports = true)
    private val prefs get() = app.getSharedPreferences("diagnostic_history", 0)

    @Test fun exportedHistoryOnlyContainsKnownEventKindsAndResults() {
        SettingsStore(app).save(home)
        assertNull(DiagnosticHistory.export(app, home))
        DiagnosticHistory.record(app, home, "connection", "connected")
        DiagnosticHistory.record(app, home, "sensor", "rejected")
        DiagnosticHistory.record(app, home, "notification", "speech_requested")
        DiagnosticHistory.record(app, home, "test", "success")
        DiagnosticHistory.record(app, home, "sensor", "posted")
        DiagnosticHistory.record(app, home, "message text", "success")
        DiagnosticHistory.record(app, home, "notification", "message text")
        assertEquals(listOf("test", "notification", "sensor", "connection"),
            DiagnosticHistory.entries(app, home).map { it.kind })
        val export = checkNotNull(DiagnosticHistory.export(app, home))
        assertTrue(export.contains("sensor · rejected"))
        for (secret in listOf("example.org", "sealedCredential", "fixture-secret", "message text")) {
            assertFalse(export.contains(secret))
            assertFalse(prefs.all.values.toString().contains(secret))
        }
    }

    @Test fun countAndAgeAreBoundedAndMalformedSavedValuesAreDiscarded() {
        SettingsStore(app).save(home)
        repeat(101) { DiagnosticHistory.record(app, home, "connection", "offline") }
        assertEquals(100, DiagnosticHistory.entries(app, home).size)
        val now = System.currentTimeMillis()
        val old = now - 49 * 3600000L
        prefs.edit().putString("events", "$now|sensor|sent\n$old|test|success\n$now|notification|private\nmalformed").apply()
        assertEquals(listOf("sent"), DiagnosticHistory.entries(app, home).map { it.result })
        assertEquals("$now|sensor|sent", prefs.getString("events", null))
    }

    @Test fun staleCallbacksCannotReadOrClearAnotherRegistration() {
        SettingsStore(app).save(home)
        for (other in listOf(home.copy(installId = "another"),
            home.copy(dashboard = checkNotNull(Dashboard.forSetup("https://other.example.org"))))) {
            DiagnosticHistory.record(app, home, "notification", "posted")
            SettingsStore(app).save(other)
            assertNull(DiagnosticHistory.export(app, other))
            DiagnosticHistory.retain(app, other)
            assertTrue(prefs.all.isEmpty())
            DiagnosticHistory.record(app, other, "sensor", "sent")
            DiagnosticHistory.record(app, home, "notification", "failed")
            DiagnosticHistory.clear(app, home)
            assertNull(DiagnosticHistory.export(app, home))
            assertEquals(listOf("sent"), DiagnosticHistory.entries(app, other).map { it.result })
            DiagnosticHistory.clear(app, other)
            assertNull(DiagnosticHistory.export(app, other))
            SettingsStore(app).save(home)
        }
    }

    @Test fun openingDiagnosticsDoesNotEnableBackgroundAccessOrPromptForPermissions() {
        shadowOf(app.getSystemService(ConnectivityManager::class.java)).setActiveNetworkInfo(null)
        SettingsStore(app).save(home)
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val host = controller.get()
        if (Product.kiosk) host.unlockSettings() else host.openPhoneDrawer()
        chooseSetting(R.id.openSettings, R.id.diagnosticSettings)
        for (id in listOf(R.id.persistentConnection, R.id.connectionCommands, R.id.testConnection, R.id.diagnosticNotifications,
            R.id.diagnosticPermissions, R.id.diagnosticBattery, R.id.diagnosticHistory, R.id.saveDiagnostics,
            R.id.clearDiagnostics)) assertTrue(settingsPage().findViewById<View>(id)!!.isShown)
        assertFalse(ConnectionPolicy.remote(app, home))
        chooseSetting(R.id.connectionCommands)
        assertTrue(ConnectionPolicy.remote(app, home))
        chooseSetting(R.id.connectionCommands)
        assertFalse(ConnectionPolicy.remote(app, home))
        assertEquals(ConnectionMode.AUTOMATIC, ConnectionPolicy.read(app, home))
        assertNull(shadowOf(host).lastRequestedPermission)
        DiagnosticHistory.record(app, home, "sensor", "rejected")
        chooseSetting(R.id.diagnosticHistory)
        val history = ShadowDialog.getLatestDialog()
        assertTrue(history.findViewById<TextView>(android.R.id.message)!!.text.contains("Sensor · rejected"))
        controller.pause().stop().destroy()
    }
}
