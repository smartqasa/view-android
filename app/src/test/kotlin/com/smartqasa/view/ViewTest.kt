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
import com.google.android.material.textfield.TextInputLayout
import com.smartqasa.view.browser.Problem
import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.core.DisplayMode
import com.smartqasa.view.core.NearbyHome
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

    @Test fun setupExplainsInvalidAddressesWithoutSavingThem() {
        val screen = launch()
        assertTrue(screen.findViewById<View>(R.id.search).isEnabled)
        assertEquals("Phone", screen.findViewById<TextView>(R.id.phone).text.toString())
        assertEquals("Tablet kiosk", screen.findViewById<TextView>(R.id.kiosk).text.toString())
        screen.findViewById<EditText>(R.id.address).setText("bad address")
        screen.findViewById<View>(R.id.open).performClick()
        assertNotNull(screen.findViewById<TextInputLayout>(R.id.addressLayout).error)
        assertNull(store.read())
    }

    @Test fun multipleSuggestionsRequireSelectionAndConfirmation() {
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.ACCESS_LOCAL_NETWORK)
        val controller = Robolectric.buildActivity(MainActivity::class.java)
        val screen = controller.get()
        val setup = SetupForm(screen) { error("Should not save a suggestion automatically") }
        controller.setup()
        setup.show()
        val candidates = listOf("10.0.2.2", "10.0.2.3").map {
            checkNotNull(NearbyHome.fromService("Home", it, 8123, null))
        }
        setup.showHomes(candidates)
        val results = screen.findViewById<ViewGroup>(R.id.homes)
        assertEquals(2, results.childCount)
        assertTrue(screen.findViewById<EditText>(R.id.address).text.isEmpty())
        results.getChildAt(1).performClick()
        assertEquals("http://10.0.2.3:8123", screen.findViewById<EditText>(R.id.address).text.toString())
        assertNull(store.read())
        screen.findViewById<View>(R.id.open).performClick()
        dialog().getButton(DialogInterface.BUTTON_NEGATIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertNull(store.read())
    }

    @Test fun remoteAddressRestoresAndEnablesHomeAssistantWebLogin() {
        val screen = launch()
        screen.findViewById<EditText>(R.id.address).setText("example.ui.nabu.casa/dash")
        screen.findViewById<View>(R.id.open).performClick()
        val saved = "https://example.ui.nabu.casa/dash"
        assertEquals(saved, store.read()?.dashboard?.url)
        val web = launch().web()
        assertEquals(saved, shadowOf(web).lastLoadedUrl)
        assertTrue(web.settings.javaScriptEnabled)
        assertTrue(web.settings.domStorageEnabled)
        assertFalse(web.settings.allowFileAccess)
        assertFalse(web.settings.allowContentAccess)
        assertEquals(WebSettings.MIXED_CONTENT_NEVER_ALLOW, web.settings.mixedContentMode)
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
        screen.findViewById<EditText>(R.id.address).setText("https://other.example.org")
        screen.onBackPressedDispatcher.onBackPressed()
        assertEquals(home.url, shadowOf(screen.web()).lastLoadedUrl)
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
        dialog().listView.performItemClick(null, 1, 1)
        assertFalse(dialog().getButton(DialogInterface.BUTTON_NEUTRAL).isShown)
        assertNull(shadowOf(screen).nextStartedActivity)
        assertTrue(checkNotNull(store.read()).display.kiosk)
        dialog().dismiss()
        screen.onBackPressedDispatcher.onBackPressed()
        dialog().listView.performItemClick(null, 2, 2)
        assertFalse(checkNotNull(store.read()).display.kiosk)
        assertEquals(View.VISIBLE, screen.findViewById<View>(R.id.toolbar).visibility)
        assertEquals(LayoutParams.BRIGHTNESS_OVERRIDE_NONE, screen.window.attributes.screenBrightness)
        assertEquals(0, screen.window.attributes.flags and LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    @Test fun phoneHelpOffersSeparateOfficialRecoveryPages() {
        val screen = launch()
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
