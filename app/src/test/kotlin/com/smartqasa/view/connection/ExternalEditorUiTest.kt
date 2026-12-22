package com.smartqasa.view.connection

import android.Manifest
import android.app.ActivityManager
import android.content.Intent
import android.net.ConnectivityManager
import android.os.Build
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.CompoundButton
import android.widget.EditText
import android.widget.TextView
import androidx.core.view.children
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

private const val CLOUD_LABEL = "Use Home Assistant Cloud"

/** Inspect the actual drawer rows, including their accessible titles and the displayed values. */
internal fun openConnectionInformation(external: String, network: String, internalAddress: String) {
    chooseSetting(R.id.openSettings)
    val page = settingsPage()
    assertNull(page.findViewById<View>(R.id.editNetwork), "Security belongs under Server settings")
    chooseSetting(R.id.dashboardSettings)
    val list = assertNotNull(page.findViewById<View>(R.id.editExternal)).parent as ViewGroup
    val header = list.children.filterIsInstance<TextView>().single { it.text.toString() == "Connection information" }
    assertTrue(header.isShown)
    val rows = list.children.drop(list.indexOfChild(header) + 1).filter { it.isClickable && it.isShown }.take(4).toList()
    assertEquals(listOf(R.id.editExternal, R.id.homeNetwork, R.id.editInternal, R.id.editNetwork), rows.map { it.id })
    val titles = listOf("Home Assistant URL", "Home network", "Internal connection URL", "Remote connection security level")
    val values = listOf(external, network, internalAddress)
    for ((index, row) in rows.withIndex()) {
        assertTrue(row.isEnabled && row.isFocusable)
        val texts = (row as ViewGroup).descendants.filterIsInstance<TextView>().filter { it.isShown }
            .map { it.text.toString() }.toList()
        assertEquals(titles[index], texts.first())
        values.getOrNull(index)?.let { assertEquals(it, texts[1]) }
        assertEquals(texts.joinToString(", "), row.contentDescription.toString())
        assertFalse(row.contentDescription.toString().contains(".ui.nabu.casa"))
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37])
class ExternalEditorUiTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val store get() = SettingsStore(app)
    private val manager get() = app.getSystemService(ConnectivityManager::class.java)
    private val local = checkNotNull(Dashboard.forSetup("http://homeassistant.local:8123/dash?room=1"))
    private val custom = "https://home.example.org:8443"
    private val cloud = "https://example.ui.nabu.casa"
    private val alias = "https://house.example.org"
    private val wifi = checkNotNull(HomeNetwork.wifi("Home"))
    private val display = DisplayMode(kiosk = Product.kiosk, keepAwake = false, brightness = 47)
    private val home = Configuration(local, display, "sealed", wifi, installId = "fixture",
        reports = true, phoneSensors = setOf("phone_wifi_signal"))

    private val MainActivity.draft get() = ViewModelProvider(this)[SetupState::class.java]
    private val MainActivity.field get() = findViewById<EditText>(R.id.remoteAddress)
    private fun MainActivity.tap(id: Int) { findViewById<View>(id).performClick() }
    private fun MainActivity.checked(id: Int) = findViewById<CompoundButton>(id).isChecked
    private fun MainActivity.shows(text: String) = findViewById<ViewGroup>(R.id.body).descendants
        .filterIsInstance<TextView>().any { it.isShown && it.text.toString() == text }

    private fun MainActivity.checkEditor() {
        assertEquals(Step.EXTERNAL, draft.step)
        assertEquals("Home Assistant URL", findViewById<TextView>(R.id.heading).text.toString())
        val toggle = findViewById<CompoundButton>(R.id.useCloud)
        assertTrue(toggle.isShown && toggle.isEnabled && toggle.isClickable)
        assertEquals(CLOUD_LABEL, toggle.text.toString())
    }

    private fun MainActivity.checkCloudEnabled(hiddenHost: String = ".ui.nabu.casa") {
        checkEditor()
        assertTrue(checked(R.id.useCloud))
        assertNull(findViewById<EditText>(R.id.remoteAddress))
        assertFalse(findViewById<View>(R.id.alwaysLink)?.isShown == true)
        assertFalse(findViewById<View>(R.id.refreshLink)?.isShown == true)
        val body = findViewById<ViewGroup>(R.id.body)
        assertFalse(body.descendants.any { view ->
            view.contentDescription?.contains(hiddenHost) == true ||
                view is TextView && view.text.contains(hiddenHost)
        })
    }

    private fun server(saved: Configuration, external: String = "Not set") =
        Robolectric.buildActivity(MainActivity::class.java).also { controller ->
            shadowOf(manager).setActiveNetworkInfo(null)
            store.save(saved)
            val screen = controller.setup().get()
            if (Product.kiosk) screen.unlockSettings() else screen.openPhoneDrawer()
            openConnectionInformation(external, if (saved.network == wifi) "Home" else "Not set",
                if (saved.dashboard == local) local.origin else "Not set")
        }

    private fun editor(saved: Configuration, external: String = "Not set") =
        server(saved, external).also { controller ->
            chooseSetting(R.id.editExternal)
            controller.get().checkEditor()
        }

    @Test fun remoteConnectionSecurityIsEditableFromTheSameServerPageAsTheUrls() {
        val screen = server(home).get()
        chooseSetting(R.id.editNetwork)
        assertEquals(Step.SECURITY, screen.draft.step)
        assertTrue(screen.checked(R.id.mostSecure))
        screen.tap(R.id.back)
        assertNull(screen.draft.step)
        assertTrue(home.sameDelivery(checkNotNull(store.read())))
        assertNull(shadowOf(screen).lastRequestedPermission)
    }

    @Test fun httpsOnlyRegistrationOpensSecurityWithoutOfferingLessSecureHttp() {
        val primary = checkNotNull(Dashboard.forSetup(custom + local.path))
        val saved = Configuration(primary, display, "sealed", installId = "fixture")
        val screen = server(saved, custom).get()
        chooseSetting(R.id.editNetwork)
        assertEquals(Step.SECURITY, screen.draft.step)
        assertFalse(screen.findViewById<View>(R.id.lessSecure)?.isShown == true)
        screen.tap(R.id.back)
        assertNull(screen.draft.step)
        assertTrue(saved.sameDelivery(checkNotNull(store.read())))
    }

    @Test fun homeNetworkOpensIndependentlyAndBackKeepsTheSameNetworkAndAddresses() {
        val saved = home.copy(remote = custom)
        val screen = server(saved, custom).get()
        chooseSetting(R.id.homeNetwork)
        assertEquals(Step.NETWORK, screen.draft.step)
        screen.tap(R.id.back)
        assertNull(screen.draft.step)
        assertTrue(saved.sameDelivery(checkNotNull(store.read())))
        assertNull(shadowOf(screen).lastRequestedPermission)
    }

    @Test fun cloudAsTheOriginalServerAlsoShowsOnlyTheFriendlyCloudLabel() {
        val primary = checkNotNull(Dashboard.forSetup(cloud + local.path))
        val saved = Configuration(primary, display, "sealed", installId = "fixture")
        val screen = editor(saved, CLOUD_LABEL).get()
        screen.checkCloudEnabled()
        assertFalse(screen.findViewById<View>(R.id.saveAddress)?.isShown == true)
        assertFalse(screen.findViewById<View>(R.id.removeRemote)?.isShown == true)
        screen.tap(R.id.back)
        assertNull(screen.draft.step)
        assertTrue(saved.sameDelivery(checkNotNull(store.read())))
    }

    @Test fun serverSuppliedCloudAliasHidesTheUrlAndBackKeepsTheStoredChoice() {
        val saved = home.copy(remote = alias, cloud = true, previousExternal = custom)
        val screen = editor(saved, CLOUD_LABEL).get()
        screen.checkCloudEnabled("house.example.org")
        assertFalse(screen.findViewById<View>(R.id.saveAddress)?.isShown == true)
        screen.tap(R.id.useCloud)
        assertFalse(screen.checked(R.id.useCloud))
        assertEquals(custom, screen.field.text.toString())
        screen.tap(R.id.back)
        assertNull(screen.draft.step)
        val unchanged = checkNotNull(store.read())
        assertTrue(saved.sameDelivery(unchanged))
        assertTrue(unchanged.cloud)
        assertEquals(alias, unchanged.remote)
        assertEquals(custom, unchanged.previousExternal)
    }

    @Test fun aManualAliasBecomesCloudOnlyAfterSelectingAndSavingTheMatchingSuggestion() {
        val saved = home.copy(remote = alias)
        val screen = editor(saved, alias).get()
        assertFalse(screen.checked(R.id.useCloud))
        assertEquals(alias, screen.field.text.toString())
        val edit = checkNotNull(screen.draft.external)
        assertNull(edit.cloud)
        // Simulate the authenticated home's suggestion without making a network request.
        edit.cloud = alias
        screen.tap(R.id.useCloud)
        screen.checkCloudEnabled("house.example.org")
        assertFalse(checkNotNull(store.read()).cloud)
        assertTrue(screen.findViewById<View>(R.id.saveAddress).isShown)
        screen.tap(R.id.saveAddress)
        screen.awaitStep(null)
        val changed = checkNotNull(store.read())
        assertTrue(changed.cloud)
        assertEquals(alias, changed.remote)
        assertEquals(saved.credential, changed.credential)
        assertEquals(saved.installId, changed.installId)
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
        val screen = editor(saved, custom).get()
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
        val controller = editor(saved, CLOUD_LABEL)
        val screen = controller.get()
        screen.checkCloudEnabled()
        screen.tap(R.id.useCloud)
        assertTrue(screen.findViewById<View>(R.id.alwaysLink).isShown)
        assertEquals(custom, screen.field.text.toString())
        val draftUrl = "https://second.example.org"
        screen.field.setText(draftUrl)
        screen.tap(R.id.alwaysLink)
        screen.tap(R.id.useCloud)
        screen.checkCloudEnabled()
        // Leaving an unlocked tablet session should discard drafts and require the PIN again.
        val restored = if (Product.kiosk) screen else controller.recreate().get()
        restored.checkCloudEnabled()
        restored.tap(R.id.useCloud)
        assertTrue(restored.checked(R.id.alwaysLink))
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
        assertTrue(screen.findViewById<View>(R.id.refreshLink).isShown)
        screen.tap(R.id.refreshLink)
        screen.awaitStep(Step.EXTERNAL)
        assertEquals(custom, screen.field.text.toString())
        assertNull(store.read()?.remote)
        assertNull(shadowOf(screen).lastRequestedPermission)
    }

    @Test fun anExternalOnlyLoginHasNoRoutingToggleAndKeepsTheOriginalServer() {
        val primary = checkNotNull(Dashboard.forSetup(custom + local.path))
        val saved = Configuration(primary, display, "sealed", installId = "fixture")
        val screen = editor(saved, custom).get()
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
        screen.checkEditor()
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
        openConnectionInformation(CLOUD_LABEL, "Home", local.origin)
        val page = settingsPage()
        for (id in listOf(R.id.changeServer, R.id.dashboardPath)) {
            assertEquals(!Product.kiosk, page.findViewById<View>(id)?.isEnabled == true)
        }
        chooseSetting(R.id.editExternal)
        screen.checkCloudEnabled()
        screen.tap(R.id.useCloud)
        screen.field.setText(custom)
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
