package com.smartqasa.view

import android.Manifest
import android.content.DialogInterface
import android.net.ConnectivityManager
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager.LayoutParams
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.view.children
import androidx.core.view.isVisible
import com.google.android.material.textfield.TextInputLayout
import com.smartqasa.view.browser.Problem
import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.core.DisplayMode
import com.smartqasa.view.core.Authorization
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
class ViewTest {
    private val store get() = SettingsStore(RuntimeEnvironment.getApplication())
    private val home = checkNotNull(Dashboard.forSetup("https://home.example.org/dash"))
    private fun launch() = Robolectric.buildActivity(MainActivity::class.java).setup().get()
    private fun dialog() = ShadowDialog.getLatestDialog() as AlertDialog
    private fun MainActivity.web() = findViewById<ViewGroup>(R.id.browser).getChildAt(0) as WebView

    private fun MainActivity.tap(id: Int) { findViewById<View>(id).performClick() }

    @Test fun kioskRelaunchWithoutASystemSplashLeavesTheDashboardUncovered() {
        store.save(Configuration(home, DisplayMode(kiosk = true)))
        val activity = launch()
        // A package replacement can resume the existing task without delivering a splash exit.
        val content = activity.findViewById<ViewGroup>(android.R.id.content)
        assertEquals(1, content.childCount)
        assertEquals(activity.findViewById<View>(R.id.swipeDashboard), content.getChildAt(0))
    }

    private fun manual(): MainActivity {
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.ACCESS_LOCAL_NETWORK)
        return launch().apply {
            tap(R.id.phone)
            tap(R.id.search)
            tap(R.id.manual)
        }
    }

    @Test fun modeComesFirstWithNoConnectionControlsOrPermissions() {
        val screen = launch()
        assertNull(shadowOf(screen).lastRequestedPermission)
        for (id in listOf(R.id.search, R.id.address, R.id.brightness, R.id.help, R.id.keepAwake,
            R.id.open, R.id.homes, R.id.login, R.id.settings)) {
            assertNull(screen.findViewById<View>(id))
        }
        assertTrue(screen.findViewById<View>(R.id.phone).contentDescription.startsWith("Phone."))
        assertTrue(screen.findViewById<View>(R.id.kiosk).contentDescription.startsWith("Kiosk."))
        screen.tap(R.id.phone)
        assertNotNull(screen.findViewById<View>(R.id.search))
        assertNull(shadowOf(screen).lastRequestedPermission)
        screen.onBackPressedDispatcher.onBackPressed()
        assertTrue(screen.findViewById<View>(R.id.phone).isSelected)
        assertNull(store.read())
    }

    @Test fun kioskRequiresConsentAndNeverStartsDiscoveryOnDismissal() {
        val screen = launch()
        for (dismiss in listOf("cancel", "negative", "outside")) {
            screen.tap(R.id.kiosk)
            when (dismiss) {
                "cancel" -> dialog().cancel()
                "negative" -> dialog().getButton(DialogInterface.BUTTON_NEGATIVE).performClick()
                else -> dialog().dismiss()
            }
            shadowOf(Looper.getMainLooper()).idle()
            assertNull(screen.findViewById<View>(R.id.search))
            assertNull(store.read())
            assertNull(shadowOf(screen).lastRequestedPermission)
        }
        screen.tap(R.id.kiosk)
        dialog().getButton(DialogInterface.BUTTON_POSITIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertNotNull(screen.findViewById<View>(R.id.search))
        assertNull(store.read())
        assertEquals(0, screen.window.attributes.flags and LayoutParams.FLAG_KEEP_SCREEN_ON)
        screen.tap(R.id.help)
        assertFalse(dialog().getButton(DialogInterface.BUTTON_NEUTRAL).isShown)
        dialog().dismiss()
        screen.onBackPressedDispatcher.onBackPressed()
        assertTrue(screen.findViewById<View>(R.id.kiosk).isSelected)
    }

    @Test fun settingsCannotEnterKioskOnCancelAndRememberAcceptedMode() {
        store.save(Configuration(home, DisplayMode()))
        val screen = launch()
        screen.tap(R.id.settings)
        val first = settingsPage()
        chooseSetting(R.id.kioskMode, R.id.kiosk)
        dialog().cancel()
        first.findViewById<View>(R.id.open)!!.performClick()
        assertFalse(checkNotNull(store.read()).display.kiosk)
        screen.tap(R.id.settings)
        val second = settingsPage()
        chooseSetting(R.id.kioskMode, R.id.kiosk)
        dialog().getButton(DialogInterface.BUTTON_POSITIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        second.findViewById<View>(R.id.open)!!.performClick()
        assertTrue(checkNotNull(store.read()).display.kiosk)
        val again = launch()
        assertEquals(View.GONE, again.findViewById<View>(R.id.toolbar).visibility)
        assertNull(again.findViewById<View>(R.id.kiosk))
    }

    @Test fun setupExplainsInvalidAddressesWithoutSavingThem() {
        val screen = manual()
        screen.findViewById<EditText>(R.id.address).setText("bad address")
        screen.tap(R.id.open)
        assertNotNull(screen.findViewById<TextInputLayout>(R.id.addressLayout).error)
        assertNull(store.read())
    }

    @Test fun remoteAddressStartsOfficialSignInAndOnlySuccessCanReplaceSettings() {
        val screen = manual()
        screen.findViewById<EditText>(R.id.address).setText("example.ui.nabu.casa/dash")
        screen.tap(R.id.open)
        val web = screen.findViewById<ViewGroup>(R.id.login).getChildAt(0) as WebView
        val request = shadowOf(web).lastLoadedUrl
        assertTrue(request.startsWith("https://example.ui.nabu.casa/auth/authorize?response_type=code"))
        assertTrue(request.contains(Authorization.encode(Authorization.CLIENT)))
        assertTrue(web.settings.javaScriptEnabled)
        assertTrue(web.settings.domStorageEnabled)
        assertFalse(web.settings.allowFileAccess)
        assertFalse(web.settings.allowContentAccess)
        assertEquals(WebSettings.MIXED_CONTENT_NEVER_ALLOW, web.settings.mixedContentMode)
        assertNull(store.read())
        screen.onBackPressedDispatcher.onBackPressed()
        assertEquals("example.ui.nabu.casa/dash", screen.findViewById<EditText>(R.id.address).text.toString())
        assertNull(store.read())
    }

    @Test fun offlineReplacementLeavesWorkingHomeIntact() {
        store.save(Configuration(home, DisplayMode()))
        val screen = launch()
        screen.tap(R.id.settings)
        chooseSetting(R.id.dashboardSettings, R.id.changeServer)
        shadowOf(screen.application).grantPermissions(Manifest.permission.ACCESS_LOCAL_NETWORK)
        screen.tap(R.id.search)
        screen.tap(R.id.manual)
        shadowOf(screen.getSystemService(ConnectivityManager::class.java)).setActiveNetworkInfo(null)
        screen.findViewById<EditText>(R.id.address).setText("another.example.org")
        screen.tap(R.id.open)
        assertEquals(screen.getString(R.string.offline), screen.findViewById<TextView>(R.id.heading).text)
        assertEquals(home.url, store.read()?.dashboard?.url)
    }

    @Test fun phoneAndKioskNeverOverlayAssistDuringLoadingOrNavigation() {
        for (kiosk in listOf(false, true)) {
            store.save(Configuration(home, DisplayMode(kiosk = kiosk)))
            val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
            val screen = controller.get()
            val web = screen.web()
            val panel = screen.findViewById<ViewGroup>(R.id.browser).parent as ViewGroup
            fun checkPage(loading: Boolean) {
                assertEquals(loading, screen.findViewById<View>(R.id.loading).isVisible)
                // Include hidden children so a dormant fallback also fails this check.
                assertEquals(setOf(R.id.browser, R.id.loading, R.id.problem), panel.children.map { it.id }.toSet())
            }
            checkPage(true)
            web.webViewClient.onPageFinished(web, home.url)
            checkPage(false)
            val other = "${home.origin}/lovelace/0"
            web.webViewClient.onPageStarted(web, other, null)
            checkPage(true)
            web.webViewClient.onPageFinished(web, other)
            checkPage(false)
            controller.pause().stop().destroy()
        }
    }

    @Test fun phoneBackUsesHistoryAndSettingsCanBeCancelled() {
        store.save(Configuration(home, DisplayMode()))
        val screen = launch()
        val web = shadowOf(screen.web())
        web.pushEntryToHistory(home.url)
        web.pushEntryToHistory("https://home.example.org/config")
        screen.onBackPressedDispatcher.onBackPressed()
        assertEquals(1, web.goBackInvocations)
        screen.findViewById<View>(R.id.settings).performClick()
        chooseSetting(R.id.dashboardSettings)
        val page = settingsPage()
        page.findViewById<EditText>(R.id.path)!!.setText("/other")
        page.onBackPressedDispatcher.onBackPressed()
        assertNotNull(page.findViewById<View>(R.id.dashboardSettings))
        page.onBackPressedDispatcher.onBackPressed()
        assertFalse(page.isShowing)
        assertEquals(home.url, store.read()?.dashboard?.url)
        assertEquals(web, shadowOf(screen.web()))
    }

    @Test fun offlineKioskKeepsHelpLocalAndBackProvidesAnExplicitExit() {
        val connectivity = RuntimeEnvironment.getApplication().getSystemService(ConnectivityManager::class.java)
        shadowOf(connectivity).setActiveNetworkInfo(null)
        store.save(Configuration(home, DisplayMode(kiosk = true, brightness = 40)))
        val screen = launch()
        assertEquals(View.GONE, screen.findViewById<View>(R.id.toolbar).visibility)
        assertEquals(screen.getString(R.string.offline), screen.findViewById<TextView>(R.id.problemTitle).text)
        assertEquals(0.4f, screen.window.attributes.screenBrightness)
        screen.findViewById<View>(R.id.retry).performClick()
        screen.findViewById<View>(R.id.options).performClick()
        val page = settingsPage()
        chooseSetting(R.id.helpPrivacy, R.id.help)
        assertFalse(dialog().getButton(DialogInterface.BUTTON_NEUTRAL).isShown)
        assertNull(shadowOf(screen).nextStartedActivity)
        assertTrue(checkNotNull(store.read()).display.kiosk)
        dialog().dismiss()
        shadowOf(Looper.getMainLooper()).idle()
        // Help returns to the active settings session.
        page.onBackPressedDispatcher.onBackPressed()
        page.findViewById<View>(R.id.kioskMode)!!.performClick()
        page.findViewById<View>(R.id.exitKiosk)!!.performClick()
        assertFalse(checkNotNull(store.read()).display.kiosk)
        assertEquals(View.VISIBLE, screen.findViewById<View>(R.id.toolbar).visibility)
        assertEquals(LayoutParams.BRIGHTNESS_OVERRIDE_NONE, screen.window.attributes.screenBrightness)
        assertEquals(0, screen.window.attributes.flags and LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    @Test fun phoneHelpOffersSeparateOfficialRecoveryPages() {
        val screen = launch()
        screen.tap(R.id.phone)
        screen.findViewById<View>(R.id.help).performClick()
        dialog().getButton(DialogInterface.BUTTON_NEUTRAL).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        val links = dialog().listView
        assertEquals(2, links.count)
        links.performItemClick(null, 1, 1)
        assertEquals("https://account.nabucasa.com/forgot-password", shadowOf(screen).nextStartedActivity.dataString)
    }

    @Test fun localPermissionIsRequestedOnDemandAndRevocationPreservesTheAddress() {
        val app = RuntimeEnvironment.getApplication()
        shadowOf(app).denyPermissions(Manifest.permission.ACCESS_LOCAL_NETWORK)
        val screen = launch()
        assertNull(shadowOf(screen).lastRequestedPermission)
        screen.tap(R.id.phone)
        screen.findViewById<View>(R.id.search).performClick()
        val request = shadowOf(screen).lastRequestedPermission
        assertEquals(listOf(Manifest.permission.ACCESS_LOCAL_NETWORK), request.requestedPermissions.toList())
        val local = checkNotNull(Dashboard.forSetup("http://homeassistant.local:8123"))
        store.save(Configuration(local, DisplayMode()))
        val resumed = launch()
        assertEquals(resumed.getString(R.string.permission_title), resumed.findViewById<TextView>(R.id.problemTitle).text)
        assertEquals(local.url, store.read()?.dashboard?.url)
    }

    @Test fun problemsDistinguishNetworkCertificateAndServerFailures() {
        assertEquals(Problem.OFFLINE, Problem.network(WebViewClient.ERROR_CONNECT, offline = true))
        assertEquals(Problem.SERVER, Problem.network(WebViewClient.ERROR_TIMEOUT, offline = false))
        assertEquals(Problem.CERTIFICATE, Problem.network(WebViewClient.ERROR_FAILED_SSL_HANDSHAKE, true))
        assertEquals(Problem.ADDRESS, Problem.http(404))
        assertEquals(Problem.ACCOUNT, Problem.http(403))
        assertEquals(Problem.SERVER, Problem.http(503))
    }
}
