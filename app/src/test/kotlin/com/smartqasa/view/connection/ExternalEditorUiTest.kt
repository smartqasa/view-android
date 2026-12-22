package com.smartqasa.view.connection

import android.Manifest
import android.app.ActivityManager
import android.content.Intent
import android.net.ConnectivityManager
import android.os.Build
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
import com.smartqasa.view.Product
import com.smartqasa.view.R
import com.smartqasa.view.SettingsStore
import com.smartqasa.view.browser.Problem
import com.smartqasa.view.chooseSetting
import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.core.DisplayMode
import com.smartqasa.view.core.HomeNetwork
import com.smartqasa.view.kiosk.SETTINGS_TIMEOUT_MS
import com.smartqasa.view.openPhoneDrawer
import com.smartqasa.view.settingsPage
import com.smartqasa.view.submitPin
import com.smartqasa.view.testPin
import com.smartqasa.view.unlockSettings
import java.util.concurrent.TimeUnit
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
import org.robolectric.shadows.ShadowDialog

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
    private val display = DisplayMode(kiosk = Product.kiosk, keepAwake = false, brightness = 47)
    private val home = Configuration(local, display, "sealed", wifi, installId = "fixture",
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
        if (Product.kiosk) screen.unlockSettings() else screen.openPhoneDrawer()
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
        assertEquals(saved.display, changed.display)
        assertEquals(saved.dashboard.url, changed.dashboard.url)
        assertEquals(saved.network, changed.network)
        if (Product.kiosk) assertTrue(screen.testPin(enroll = false).check("4792", 10))
        assertEquals(saved.phoneSensors, changed.phoneSensors)
    }

    @Test fun cloudTogglePreservesDraftAcrossPageChangesAndPhoneRecreationUntilBack() {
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
        // Leaving an unlocked tablet session should discard drafts and require the PIN again.
        val restored = if (Product.kiosk) screen else controller.recreate().get()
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
        val saved = Configuration(primary, display, "sealed", installId = "fixture")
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
        if (Build.VERSION.SDK_INT < 33)
            shadowOf(app).grantPermissions(app.packageName + ".DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
        shadowOf(app).denyPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        assertNotNull(manager.activeNetwork)
        store.save(home)
        val screen = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        assertEquals(View.VISIBLE, screen.findViewById<View>(R.id.awayConnection).visibility)
        assertEquals(screen.getString(R.string.external_recovery), screen.findViewById<TextView>(R.id.problemDetail).text)
        if (Product.kiosk) screen.testPin()
        screen.tap(R.id.awayConnection)
        if (Product.kiosk) {
            assertNull(screen.draft.step)
            assertNotNull(ShadowDialog.getLatestDialog().findViewById<View>(R.id.kiosk_pin))
            submitPin("1111")
            assertNull(screen.draft.step)
            assertTrue(home.sameDelivery(checkNotNull(store.read())))
            submitPin()
        }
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

    @Test fun idleTabletAddressEditExpiresWithoutSavingOrReopeningUnlockedSettings() {
        if (!Product.kiosk) return
        val screen = editor(home).get()
        screen.field.setText(custom)
        val main = shadowOf(Looper.getMainLooper())
        main.idleFor(SETTINGS_TIMEOUT_MS - 5_000, TimeUnit.MILLISECONDS)
        screen.onUserInteraction()
        main.idleFor(10_000, TimeUnit.MILLISECONDS)
        assertEquals(Step.EXTERNAL, screen.draft.step)
        main.idleFor(SETTINGS_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        assertNull(screen.draft.step)
        assertNull(store.read()?.remote)
        screen.controls()
        assertNotNull(ShadowDialog.getLatestDialog().findViewById<View>(R.id.kiosk_pin))
    }

    @Test fun serverSettingsRespectLockTaskAndHomeRelocksTheTabletBeforeALateSave() {
        shadowOf(manager).setActiveNetworkInfo(null)
        val saved = home.copy(remote = cloud)
        store.save(saved)
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val screen = controller.get()
        val tasks = screen.getSystemService(ActivityManager::class.java)
        if (Product.kiosk) {
            shadowOf(tasks).setLockTaskModeState(ActivityManager.LOCK_TASK_MODE_LOCKED)
            screen.unlockSettings()
        } else screen.openPhoneDrawer()
        chooseSetting(R.id.openSettings, R.id.dashboardSettings)
        val page = settingsPage()
        for (id in listOf(R.id.homeNetwork, R.id.editInternal, R.id.editExternal)) {
            assertTrue(assertNotNull(page.findViewById<View>(id)).isEnabled)
        }
        for (id in listOf(R.id.changeServer, R.id.dashboardPath)) {
            assertEquals(!Product.kiosk, page.findViewById<View>(id)?.isEnabled == true)
        }
        chooseSetting(R.id.editExternal)
        assertEquals(Step.EXTERNAL, screen.draft.step)
        screen.tap(R.id.alwaysLink)
        val save = screen.findViewById<View>(R.id.saveAddress)
        if (Product.kiosk) {
            controller.newIntent(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME))
        } else screen.tap(R.id.back)
        shadowOf(Looper.getMainLooper()).idle()
        assertNull(screen.draft.step)
        save.performClick()
        assertNull(screen.draft.step)
        assertTrue(saved.sameDelivery(checkNotNull(store.read())))
        if (Product.kiosk) {
            assertEquals(ActivityManager.LOCK_TASK_MODE_LOCKED, tasks.lockTaskModeState)
            screen.controls()
            assertNotNull(ShadowDialog.getLatestDialog().findViewById<View>(R.id.kiosk_pin))
            assertTrue(screen.testPin(enroll = false).enabled)
        }
        controller.pause().stop().destroy()
    }
}
