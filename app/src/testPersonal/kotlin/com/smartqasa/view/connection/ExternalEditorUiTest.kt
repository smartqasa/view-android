package com.smartqasa.view.connection

import android.Manifest
import android.net.ConnectivityManager
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.EditText
import android.widget.TextView
import androidx.core.view.descendants
import androidx.lifecycle.ViewModelProvider
import com.google.android.material.textfield.TextInputLayout
import com.smartqasa.view.Configuration
import com.smartqasa.view.MainActivity
import com.smartqasa.view.R
import com.smartqasa.view.SettingsStore
import com.smartqasa.view.browser.Problem
import com.smartqasa.view.chooseSetting
import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.core.DisplayMode
import com.smartqasa.view.core.HomeNetwork
import com.smartqasa.view.openPhoneDrawer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37])
class ExternalEditorUiTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val store get() = SettingsStore(app)
    private val manager get() = app.getSystemService(ConnectivityManager::class.java)
    private val local = checkNotNull(Dashboard.forSetup("http://homeassistant.local:8123/dash?room=1"))
    private val custom = "https://home.example.org:8443"
    private val cloud = "https://example.ui.nabu.casa"
    private val wifi = checkNotNull(HomeNetwork.wifi("Home"))
    private val home = Configuration(local, DisplayMode(), "sealed", wifi, installId = "fixture",
        reports = true, phoneSensors = setOf("phone_wifi_signal"))

    private val MainActivity.draft get() = ViewModelProvider(this)[SetupState::class.java]
    private val MainActivity.field get() = findViewById<EditText>(R.id.remoteAddress)
    private fun MainActivity.tap(id: Int) { findViewById<View>(id).performClick() }
    private fun MainActivity.checked(id: Int) = findViewById<CheckBox>(id).isChecked
    private fun MainActivity.shows(text: String) = findViewById<ViewGroup>(R.id.body).descendants
        .filterIsInstance<TextView>().any { it.text.toString() == text }

    private fun editor(saved: Configuration) = Robolectric.buildActivity(MainActivity::class.java).also { controller ->
        shadowOf(manager).setActiveNetworkInfo(null)
        store.save(saved)
        val screen = controller.setup().get()
        screen.openPhoneDrawer()
        chooseSetting(R.id.openSettings, R.id.dashboardSettings, R.id.editExternal)
        assertEquals(Step.EXTERNAL, screen.draft.step)
        assertEquals(screen.getString(R.string.external_title), screen.findViewById<TextView>(R.id.heading).text)
    }

    private fun MainActivity.awaitStep(expected: Step?) {
        for (attempt in 1..200) {
            shadowOf(Looper.getMainLooper()).idle()
            if (draft.step != Step.CHECKING) break
            Thread.sleep(5)
        }
        assertEquals(expected, draft.step)
    }

    @Test fun manualAddressRejectsInvalidInputsAndSavesUseEverywhereForThisHome() {
        val saved = home.copy(remote = custom)
        val screen = editor(saved).get()
        assertTrue(screen.shows(screen.getString(R.string.external_hint)))
        assertFalse(screen.checked(R.id.useCloud))
        assertFalse(screen.checked(R.id.alwaysLink))
        assertEquals(custom, screen.field.text.toString())
        for (input in listOf("http://home.example.org", "https://home.example.org/path", "https://user@example.org")) {
            screen.field.setText(input)
            screen.tap(R.id.saveAddress)
            assertEquals(Step.EXTERNAL, screen.draft.step)
            assertEquals(screen.getString(R.string.external_invalid),
                screen.findViewById<TextInputLayout>(R.id.addressLayout).error.toString())
            assertTrue(saved.sameDelivery(checkNotNull(store.read())))
        }
        // A normalized equivalent URL exercises Save without requiring a real Android Keystore.
        screen.field.setText("  HTTPS://Home.Example.ORG:8443/ ")
        screen.tap(R.id.alwaysLink)
        assertFalse(checkNotNull(store.read()).alwaysRemote)
        screen.tap(R.id.saveAddress)
        screen.awaitStep(null)
        val changed = checkNotNull(store.read())
        assertTrue(changed.alwaysRemote)
        assertEquals(custom + local.path, changed.route(wifi)?.url)
        assertEquals(saved.installId, changed.installId)
        assertEquals(saved.phoneSensors, changed.phoneSensors)
    }

    @Test fun togglingCloudKeepsUnsavedTextAcrossRecreationAndBackDiscardsIt() {
        val saved = home.copy(remote = cloud, previousExternal = custom)
        val controller = editor(saved)
        val screen = controller.get()
        assertTrue(screen.checked(R.id.useCloud))
        assertTrue(screen.shows(cloud))
        assertNull(screen.findViewById<EditText>(R.id.remoteAddress))
        assertNotNull(screen.findViewById<View>(R.id.refreshLink))
        screen.tap(R.id.useCloud)
        assertEquals(custom, screen.field.text.toString())
        val draftUrl = "https://second.example.org"
        screen.field.setText(draftUrl)
        screen.tap(R.id.alwaysLink)
        screen.tap(R.id.useCloud)
        assertTrue(screen.shows(cloud))
        val restored = controller.recreate().get()
        assertTrue(restored.checked(R.id.useCloud))
        assertTrue(restored.checked(R.id.alwaysLink))
        restored.tap(R.id.useCloud)
        assertEquals(draftUrl, restored.field.text.toString())
        restored.tap(R.id.back)
        assertNull(restored.draft.step)
        val unchanged = checkNotNull(store.read())
        assertTrue(saved.sameDelivery(unchanged))
        assertEquals(custom, unchanged.previousExternal)
    }

    @Test fun offlineCloudDiscoveryReturnsToManualEntryWithoutDiscardingInput() {
        val screen = editor(home).get()
        assertNull(screen.findViewById<View>(R.id.removeRemote))
        screen.field.setText(custom)
        screen.tap(R.id.useCloud)
        screen.awaitStep(Step.EXTERNAL)
        assertFalse(screen.checked(R.id.useCloud))
        assertTrue(screen.shows(screen.getString(R.string.external_missing)))
        assertEquals(custom, screen.field.text.toString())
        screen.tap(R.id.refreshLink)
        screen.awaitStep(Step.EXTERNAL)
        assertEquals(custom, screen.field.text.toString())
        assertNull(store.read()?.remote)
        assertNull(shadowOf(screen).lastRequestedPermission)
    }

    @Test fun anExternalOnlyLoginHasNoRoutingToggleAndKeepsTheOriginalServer() {
        val primary = checkNotNull(Dashboard.forSetup(custom + local.path))
        val saved = Configuration(primary, DisplayMode(), "sealed", installId = "fixture")
        val screen = editor(saved).get()
        assertTrue(screen.shows(screen.getString(R.string.external_only_hint)))
        assertEquals(custom, screen.field.text.toString())
        assertNull(screen.findViewById<View>(R.id.alwaysLink))
        assertNull(screen.findViewById<View>(R.id.removeRemote))
        screen.tap(R.id.saveAddress)
        screen.awaitStep(null)
        val unchanged = checkNotNull(store.read())
        assertTrue(saved.sameDelivery(unchanged))
        assertEquals(primary.url, unchanged.route(null)?.url)
    }

    @Test @Config(sdk = [31, 37])
    fun awayFromTheTrustedNetworkOpensRecoveryWithNoRegistrationOrPermissionChanges() {
        shadowOf(app).denyPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        assertNotNull(manager.activeNetwork)
        store.save(home)
        val screen = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        assertEquals(View.VISIBLE, screen.findViewById<View>(R.id.awayConnection).visibility)
        assertEquals(screen.getString(R.string.external_recovery), screen.findViewById<TextView>(R.id.problemDetail).text)
        screen.tap(R.id.awayConnection)
        assertEquals(Step.EXTERNAL, screen.draft.step)
        assertEquals("", screen.field.text.toString())
        screen.field.setText(custom)
        screen.tap(R.id.back)
        assertNull(screen.draft.step)
        assertEquals(View.VISIBLE, screen.findViewById<View>(R.id.awayConnection).visibility)
        assertTrue(home.sameDelivery(checkNotNull(store.read())))
        assertNull(shadowOf(screen).lastRequestedPermission)
    }

    @Test fun staleEditorCannotOverwriteAnotherRegistration() {
        val screen = editor(home).get()
        screen.field.setText(custom)
        val replacement = home.copy(installId = "other")
        store.save(replacement)
        screen.tap(R.id.saveAddress)
        assertEquals(Step.ERROR, screen.draft.step)
        assertEquals(Problem.NETWORK, screen.draft.failure)
        assertTrue(replacement.sameDelivery(checkNotNull(store.read())))
    }
}
