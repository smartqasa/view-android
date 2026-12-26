package com.smartqasa.view

import android.net.ConnectivityManager
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CompoundButton
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.ViewModelProvider
import com.smartqasa.view.browser.Problem
import com.smartqasa.view.connection.HomeRoutes
import com.smartqasa.view.connection.SetupState
import com.smartqasa.view.connection.Step
import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.core.DisplayMode
import com.smartqasa.view.core.HomeNetwork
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
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37])
class PrivacyTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val store get() = SettingsStore(app)
    private val home = checkNotNull(Dashboard.forSetup("https://home.example.org/portal"))
    private fun launch() = Robolectric.buildActivity(MainActivity::class.java).setup().get()
    private fun MainActivity.tap(id: Int) { findViewById<View>(id).performClick() }
    private fun dialog() = ShadowDialog.getLatestDialog() as AlertDialog

    private fun checkPolicy(screen: MainActivity) {
        val policy = dialog()
        val message = checkNotNull(policy.findViewById<TextView>(android.R.id.message)).text.toString()
        for (phrase in listOf("SmartQasa LLC", "SmartQasa View", "SmartQasa Portal", "HTTP", "microphone", "front camera",
            "accessibility", "Clear local data", "support@smartqasa.net")) {
            assertTrue(message.contains(phrase), phrase)
        }
        assertFalse(message.contains("color-scheme"))
        assertFalse(message.contains("<p>"))
        assertNull(shadowOf(screen).lastRequestedPermission)
        assertNull(shadowOf(screen).nextStartedActivity)
        policy.dismiss()
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test fun policyIsAvailableBeforeAnyPermissionAndFromOfflineSettings() {
        shadowOf(app.getSystemService(ConnectivityManager::class.java)).setActiveNetworkInfo(null)
        val start = launch()
        start.tap(R.id.learn)
        start.tap(R.id.privacyPolicy)
        checkPolicy(start)
        assertNull(store.read())
        start.tap(R.id.privacyPolicy)
        checkPolicy(start)
        store.save(Configuration(home, DisplayMode()))
        val screen = launch()
        assertEquals(Product.kiosk, store.read()?.display?.kiosk)
        if (Product.kiosk) screen.unlockSettings() else screen.openPhoneDrawer()
        chooseSetting(R.id.openSettings, R.id.helpPrivacy, R.id.privacyPolicy)
        checkPolicy(screen)
        assertEquals(home.url, store.read()?.dashboard?.url)
    }

    @Test fun kioskPolicyStaysInsideTheApp() {
        store.save(Configuration(home, DisplayMode(kiosk = true)))
        val screen = launch()
        screen.unlockSettings()
        chooseSetting(R.id.openSettings, R.id.helpPrivacy, R.id.privacyPolicy)
        checkPolicy(screen)
        assertTrue(checkNotNull(store.read()).display.kiosk)
    }

    @Test fun manualRemoteEntryNeverNeedsDiscoveryEvenWhenGoingBack() {
        val screen = launch()
        screen.tap(R.id.learn)
        screen.tap(R.id.manual)
        screen.onBackPressedDispatcher.onBackPressed()
        assertNotNull(screen.findViewById<View>(R.id.privacyPolicy))
        screen.tap(R.id.back)
        assertNotNull(screen.findViewById<View>(R.id.search))
        screen.tap(R.id.learn)
        screen.tap(R.id.manual)
        screen.findViewById<EditText>(R.id.address).setText(home.url)
        screen.tap(R.id.open)
        assertNotNull(screen.findViewById<View>(R.id.login))
        assertNull(shadowOf(screen).lastRequestedPermission)
    }

    @Test fun registrationAndReportingAreSeparateAndStatusChoiceSurvivesRetry() {
        val screen = launch()
        val draft = ViewModelProvider(screen)[SetupState::class.java]
        draft.go(Step.NAME)
        val reports = screen.findViewById<CompoundButton>(R.id.reports)
        fun button() = screen.findViewById<Button>(R.id.next).text
        assertTrue(reports.isChecked)
        assertEquals(screen.getString(R.string.register_with_status), button())
        reports.performClick()
        assertFalse(draft.reports)
        assertEquals(screen.getString(R.string.register_device), button())
        draft.fail(Problem.REGISTRATION, Step.NAME)
        screen.tap(R.id.retry)
        assertFalse(screen.findViewById<CompoundButton>(R.id.reports).isChecked)
        assertEquals(screen.getString(R.string.register_device), button())
        assertNull(store.read())
    }

    @Test fun unavailableOrFailedRegistrationCannotOpenOrReplaceTheSavedHome() {
        store.save(Configuration(home, DisplayMode(), installId = "existing", reports = false))
        val screen = launch()
        screen.openPhoneDrawer()
        chooseSetting(R.id.openSettings, R.id.dashboardSettings, R.id.changeServer)
        val draft = ViewModelProvider(screen)[SetupState::class.java]
        assertFalse(draft.reports)
        screen.tap(R.id.learn)
        screen.tap(R.id.manual)
        screen.findViewById<EditText>(R.id.address).setText("https://new.example.org")
        screen.tap(R.id.open)
        assertTrue(draft.reports)
        fun actions(): Set<Int> {
            val body = screen.findViewById<ViewGroup>(R.id.body)
            return (0 until body.childCount).map { body.getChildAt(it) }.filterIsInstance<Button>()
                .map { it.id }.toSet()
        }
        draft.fail(Problem.INTEGRATION, Step.NAME)
        assertEquals(setOf(R.id.retry, R.id.manual, R.id.help), actions())
        draft.fail(Problem.REGISTRATION, Step.NAME)
        assertEquals(setOf(R.id.retry, R.id.manual, R.id.help), actions())
        // A late transition without a valid registration must also fail closed.
        draft.go(Step.LOCAL)
        screen.tap(R.id.next)
        assertEquals(Step.ERROR, draft.step)
        assertEquals(Problem.REGISTRATION, draft.failure)
        assertNull(screen.findViewById<View>(R.id.browser))
        val previous = checkNotNull(store.read())
        assertEquals(home.url, previous.dashboard.url)
        assertEquals("existing", previous.installId)
        assertFalse(previous.reports)
    }

    @Test fun renewingTheSameLegacyProfileIsTheOnlySignInException() {
        val draft = SetupState()
        val saved = Configuration(home, DisplayMode(), credential = "")
        draft.start(saved)
        assertFalse(draft.legacySignIn)
        draft.start(saved, signInAgain = true)
        assertTrue(draft.legacySignIn)
        draft.site = Dashboard.forSetup("https://another.example.org")
        assertFalse(draft.legacySignIn)
        draft.start(saved.copy(installId = "already-registered"), signInAgain = true)
        assertFalse(draft.legacySignIn)
        assertFalse(draft.reports)
    }

    @Test fun wifiNameIsReadOnlyForSetupOrAnActiveWifiRuleAndNeverByBackgroundAlerts() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val wifi = HomeNetwork.wifi("Fixture")
        val local = checkNotNull(Dashboard.forSetup("http://homeassistant.local:8123/portal"))
        val saved = Configuration(local, DisplayMode(), network = wifi, remote = "https://example.ui.nabu.casa")
        var reads = 0
        val routes = HomeRoutes(app, controller.get().lifecycle) { includeWifi ->
            if (includeWifi) { reads++; wifi } else null
        }
        assertEquals(home.url, routes.resolve(Configuration(home, DisplayMode()))?.url)
        routes.resolve(saved.copy(network = HomeNetwork.ETHERNET))
        routes.resolve(saved.copy(network = HomeNetwork.VPN))
        routes.resolve(saved.copy(network = "any"))
        assertEquals(0, reads)
        assertEquals(wifi, routes.forSetup())
        assertEquals(local.url, routes.resolve(saved)?.url)
        controller.pause().stop()
        val service = HomeRoutes(app) { error("Unexpected Wi-Fi read from service") }
        for (background in listOf(routes, service)) {
            assertNull(background.forSetup())
            assertEquals(saved.remote, background.resolve(saved)?.origin)
            assertNull(background.resolve(Configuration(local, DisplayMode(), network = wifi)))
        }
        assertEquals(2, reads)
        controller.restart().start().resume()
        assertEquals(local.url, routes.resolve(saved)?.url)
        assertEquals(3, reads)
        controller.pause().stop().destroy()
    }
}
