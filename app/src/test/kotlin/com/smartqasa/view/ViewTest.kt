package com.smartqasa.view

import android.Manifest
import android.animation.ValueAnimator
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
import org.robolectric.util.ReflectionHelpers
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
    private val home = checkNotNull(Dashboard.forSetup("https://home.example.org/portal"))
    private fun launch() = Robolectric.buildActivity(MainActivity::class.java).setup().get()
    private fun dialog() = ShadowDialog.getLatestDialog() as AlertDialog
    private fun MainActivity.web() = findViewById<ViewGroup>(R.id.browser).getChildAt(0) as WebView

    private fun MainActivity.tap(id: Int) { findViewById<View>(id).performClick() }

    private fun scale(value: Float) = ReflectionHelpers.callStaticMethod<Unit>(ValueAnimator::class.java,
        "setDurationScale", ReflectionHelpers.ClassParameter.from(Float::class.javaPrimitiveType!!, value))

    @Test fun coldLaunchExtendsOnlyTheTabletAnimationWhileTheDashboardStarts() {
        val original = ValueAnimator.getDurationScale()
        try {
            scale(1f)
            store.save(Configuration(home, DisplayMode(kiosk = Product.kiosk)))
            // Capture the overlay before Robolectric's visible() completes the first draw.
            val screen = Robolectric.buildActivity(MainActivity::class.java).create().start().resume().get()
            val brand = assertNotNull(screen.findViewById<View>(R.id.launch_brand))
            assertEquals(home.url, shadowOf(screen.web()).lastLoadedUrl)
            brand.viewTreeObserver.dispatchOnPreDraw()
            val animator = ReflectionHelpers.getField<ValueAnimator>(brand, "animator")
            assertEquals(if (Product.kiosk) 1_270L else 1_020L, animator.duration)
            brand.performClick()
            assertNull(screen.findViewById<View>(R.id.launch_brand))
            assertEquals(home.url, shadowOf(screen.web()).lastLoadedUrl)
        } finally {
            scale(original)
        }
    }

    @Test fun kioskRelaunchWithoutASystemSplashLeavesTheDashboardUncovered() {
        store.save(Configuration(home, DisplayMode(kiosk = true)))
        val activity = launch()
        // A package replacement can resume the existing task without delivering a splash exit.
        shadowOf(Looper.getMainLooper()).idleFor(2100, java.util.concurrent.TimeUnit.MILLISECONDS)
        val content = activity.findViewById<ViewGroup>(android.R.id.content)
        assertEquals(1, content.childCount)
        assertEquals(activity.findViewById<View>(R.id.dashboardRoot), content.getChildAt(0))
    }

    @Test fun systemAnimationPreferenceAndBackgroundingNeverLeaveBrandingInFrontOfSetup() {
        val original = ValueAnimator.getDurationScale()
        try {
            scale(0f)
            val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
            val screen = controller.get()
            assertNull(screen.findViewById<View>(R.id.launch_brand))
            scale(1f)
            screen.showLaunchBrand()
            assertNotNull(screen.findViewById<View>(R.id.launch_brand))
            controller.pause().stop()
            assertNull(screen.findViewById<View>(R.id.launch_brand))
            controller.destroy()
        } finally {
            scale(original)
        }
    }

    private fun manual(): MainActivity {
        val app = RuntimeEnvironment.getApplication()
        app.useDiscoveryWifi()
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_LOCAL_NETWORK)
        return launch().apply {
            tap(R.id.search)
            tap(R.id.manual)
        }
    }

    @Test fun freshInstallGoesStraightToWelcomeAndBackNeverOffersAChooser() {
        val screen = launch()
        val state = androidx.lifecycle.ViewModelProvider(screen)[com.smartqasa.view.connection.SetupState::class.java]
        assertEquals(Product.kiosk, state.mode?.kiosk)
        val actions = screen.findViewById<ViewGroup>(R.id.body).children.filter { it.isVisible && it.isClickable }
        assertEquals(listOf(R.id.search, R.id.learn), actions.map { it.id }.toList())
        assertEquals(screen.getString(R.string.connect_server), screen.findViewById<TextView>(R.id.search).text)
        assertEquals(screen.getString(R.string.learn_more), screen.findViewById<TextView>(R.id.learn).text)
        assertNull(screen.findViewById<View>(R.id.phone))
        assertNull(screen.findViewById<View>(R.id.kiosk))
        assertNull(shadowOf(screen).lastRequestedPermission)
        screen.onBackPressedDispatcher.onBackPressed()
        assertTrue(screen.isFinishing)
        assertNull(store.read())
    }

    @Test fun phoneUsesTheWholeSafeAreaAndItsDrawerNeverOffersKiosk() {
        store.save(Configuration(home, DisplayMode()))
        val screen = launch()
        val dashboard = screen.findViewById<android.widget.LinearLayout>(R.id.dashboardRoot)
        assertEquals(1, dashboard.childCount)
        assertEquals(android.view.ViewGroup.LayoutParams.MATCH_PARENT, dashboard.getChildAt(0).layoutParams.height)
        val bars = androidx.core.graphics.Insets.of(12, 60, 8, 30)
        val edges = androidx.core.view.WindowInsetsCompat.Builder()
            .setInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars(), bars).build()
        val remaining = androidx.core.view.ViewCompat.dispatchApplyWindowInsets(dashboard, edges)
        assertTrue(remaining.isConsumed)
        assertEquals(listOf(12, 60, 8, 30), listOf(dashboard.paddingLeft, dashboard.paddingTop,
            dashboard.paddingRight, dashboard.paddingBottom))
        screen.openPhoneDrawer()
        val menu = settingsPage()
        chooseSetting(R.id.openSettings)
        for (id in listOf(R.id.kioskMode, R.id.kiosk, R.id.remoteSettings,
            R.id.wakeOnMotion, R.id.blankDisplay, R.id.pinSettings, R.id.homeApp, R.id.startOnBoot))
            assertNull(menu.findViewById<View>(id))
        assertNotNull(menu.findViewById<View>(R.id.returnHome))
        assertNotNull(menu.findViewById<View>(R.id.messageSettings))
        assertNotNull(menu.findViewById<View>(R.id.dashboardSettings))
        assertNull(menu.findViewById<View>(R.id.sharingSettings))
        chooseSetting(R.id.settings_back, R.id.reload)
        assertFalse(menu.isShowing)
        assertFalse(checkNotNull(store.read()).display.kiosk)
    }

    @Test fun newKioskOffersMotionOnceAndHonorsTapOnlyAndExistingTimer() {
        org.junit.Assume.assumeTrue(Product.kiosk)
        val app = RuntimeEnvironment.getApplication()
        app.addFrontCamera()
        val tablet = app.getSharedPreferences("tablet", 0)
        fun enterKiosk(): MainActivity {
            val screen = launch()
            val state = androidx.lifecycle.ViewModelProvider(screen)[com.smartqasa.view.connection.SetupState::class.java]
            state.result = Configuration(home, checkNotNull(state.mode))
            state.go(com.smartqasa.view.connection.Step.DONE)
            shadowOf(Looper.getMainLooper()).idle()
            return screen
        }
        val first = enterKiosk()
        assertEquals(first.getString(R.string.motion_tap_only), dialog().getButton(DialogInterface.BUTTON_NEGATIVE).text)
        assertNull(shadowOf(first).lastRequestedPermission)
        dialog().getButton(DialogInterface.BUTTON_NEGATIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(tablet.getBoolean("motion", true))
        tablet.edit().putInt("minutes", 15).apply()
        app.getSharedPreferences("view", 0).edit().clear().commit()
        val next = enterKiosk()
        assertFalse(dialog().isShowing)
        assertNull(shadowOf(next).lastRequestedPermission)
        assertFalse(tablet.getBoolean("motion", true))
        assertEquals(15, tablet.getInt("minutes", -1))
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
        screen.findViewById<EditText>(R.id.address).setText("example.ui.nabu.casa/portal")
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
        assertEquals("example.ui.nabu.casa/portal", screen.findViewById<EditText>(R.id.address).text.toString())
        assertNull(store.read())
    }

    @Test fun offlineReplacementLeavesWorkingHomeIntact() {
        RuntimeEnvironment.getApplication().useDiscoveryWifi()
        store.save(Configuration(home, DisplayMode()))
        val screen = launch()
        screen.openPhoneDrawer()
        chooseSetting(R.id.openSettings, R.id.dashboardSettings, R.id.changeServer)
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

    @Test fun areaHandleFollowsPortalRouteIncludingSameDocumentNavigation() {
        store.save(Configuration(home, DisplayMode()))
        val host = launch()
        val root = host.findViewById<SettingsSwipeLayout>(R.id.dashboardRoot)
        val web = host.web()
        val client = web.webViewClient
        fun visit(url: String) = client.doUpdateVisitedHistory(web, url, false)
        visit("${home.origin}/smartqasa-portal/kitchen?test=1")
        assertTrue(root.portal)
        visit("${home.origin}/lovelace/0")
        assertFalse(root.portal)
        visit("${home.origin}/smartqasa-portal")
        assertTrue(root.portal)
        visit("${home.origin}/smartqasa-portal-test")
        assertFalse(root.portal)
        visit("https://other.example.org/smartqasa-portal")
        assertFalse(root.portal)
    }

    @Test fun phoneBackUsesHistoryAndSettingsCanBeCancelled() {
        store.save(Configuration(home, DisplayMode()))
        val screen = launch()
        val web = shadowOf(screen.web())
        web.pushEntryToHistory(home.url)
        web.pushEntryToHistory("https://home.example.org/config")
        screen.onBackPressedDispatcher.onBackPressed()
        assertEquals(1, web.goBackInvocations)
        screen.openPhoneDrawer()
        chooseSetting(R.id.openSettings, R.id.dashboardSettings)
        val page = settingsPage()
        assertNull(page.findViewById<View>(R.id.open))
        chooseSetting(R.id.dashboardPath)
        val editor = dialog()
        val path = editor.findViewById<EditText>(R.id.path)!!
        path.setText("/other")
        editor.onBackPressedDispatcher.onBackPressed()
        dialog().getButton(DialogInterface.BUTTON_NEGATIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(editor.isShowing)
        assertEquals("/other", path.text.toString())
        editor.onBackPressedDispatcher.onBackPressed()
        dialog().getButton(DialogInterface.BUTTON_POSITIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(editor.isShowing)
        page.onBackPressedDispatcher.onBackPressed()
        assertNotNull(page.findViewById<View>(R.id.dashboardSettings))
        page.onBackPressedDispatcher.onBackPressed()
        assertNotNull(page.findViewById<View>(R.id.openSettings))
        page.onBackPressedDispatcher.onBackPressed()
        settleDrawer()
        assertFalse(page.isShowing)
        assertEquals(home.url, store.read()?.dashboard?.url)
        assertEquals(web, shadowOf(screen.web()))
    }

    @Test fun dashboardValuesUseExplicitApplyAndStatusIsSeparateFromRegistration() {
        store.save(Configuration(home, DisplayMode(), credential = "session", installId = "fixture", reports = true))
        val screen = launch()
        screen.openPhoneDrawer()
        val settings = settingsPage()
        chooseSetting(R.id.openSettings, R.id.sharingSettings, R.id.reports)
        assertFalse(checkNotNull(store.read()).reports)
        assertEquals("fixture", store.read()?.installId)
        settings.findViewById<View>(R.id.reportDetail)!!.performClick()
        assertEquals(screen.getString(R.string.report_detail), dialog().findViewById<TextView>(android.R.id.message)!!.text)
        dialog().dismiss()
        settings.findViewById<View>(R.id.reports)!!.performClick()
        assertFalse(checkNotNull(store.read()).reports)
        dialog().getButton(DialogInterface.BUTTON_POSITIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(checkNotNull(store.read()).reports)
        settings.onBackPressedDispatcher.onBackPressed()
        settings.findViewById<View>(R.id.dashboardSettings)!!.performClick()
        settings.findViewById<View>(R.id.dashboardPath)!!.performClick()
        val edit = dialog()
        val field = edit.findViewById<EditText>(R.id.path)!!
        val apply = edit.getButton(DialogInterface.BUTTON_POSITIVE)
        assertFalse(apply.isEnabled)
        field.setText("https://other.example.org/")
        apply.performClick()
        assertNotNull(edit.findViewById<TextInputLayout>(R.id.pathLayout)!!.error)
        assertEquals(home.url, store.read()?.dashboard?.url)
        field.setText("/other")
        apply.performClick()
        assertEquals("/other", store.read()?.dashboard?.path)
        assertEquals("fixture", store.read()?.installId)
        assertTrue(settings.isShowing)
        assertTrue(settings.findViewById<View>(R.id.dashboardPath)!!.contentDescription.contains("/other"))
    }

    @Test fun offlineKioskKeepsHelpLocalAndBackProvidesAnExplicitExit() {
        val connectivity = RuntimeEnvironment.getApplication().getSystemService(ConnectivityManager::class.java)
        shadowOf(connectivity).setActiveNetworkInfo(null)
        store.save(Configuration(home, DisplayMode(kiosk = true, brightness = 40)))
        val screen = launch()
        assertEquals(1, screen.findViewById<android.widget.LinearLayout>(R.id.dashboardRoot).childCount)
        assertEquals(screen.getString(R.string.offline), screen.findViewById<TextView>(R.id.problemTitle).text)
        assertEquals(0.4f, screen.window.attributes.screenBrightness)
        screen.findViewById<View>(R.id.retry).performClick()
        screen.testPin()
        screen.findViewById<View>(R.id.options).performClick()
        submitPin()
        val page = settingsPage()
        chooseSetting(R.id.openSettings, R.id.helpPrivacy, R.id.help)
        assertFalse(dialog().getButton(DialogInterface.BUTTON_NEUTRAL).isShown)
        assertNull(shadowOf(screen).nextStartedActivity)
        assertTrue(checkNotNull(store.read()).display.kiosk)
        dialog().dismiss()
        shadowOf(Looper.getMainLooper()).idle()
        // Help returns to the active settings session.
        page.onBackPressedDispatcher.onBackPressed()
        page.findViewById<View>(R.id.kioskMode)!!.performClick()
        assertNull(page.findViewById<View>(R.id.exitKiosk))
        assertTrue(checkNotNull(store.read()).display.kiosk)
    }

    @Test fun phoneHelpOffersSeparateOfficialRecoveryPages() {
        org.junit.Assume.assumeFalse(Product.kiosk)
        val screen = launch()
        assertNull(screen.findViewById<View>(R.id.help))
        screen.tap(R.id.learn)
        screen.tap(R.id.help)
        dialog().getButton(DialogInterface.BUTTON_NEUTRAL).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        val links = dialog().listView
        assertEquals(2, links.count)
        links.performItemClick(null, 1, 1)
        assertEquals("https://account.nabucasa.com/forgot-password", shadowOf(screen).nextStartedActivity.dataString)
    }

    @Test fun localPermissionIsRequestedOnDemandAndRevocationPreservesTheAddress() {
        val app = RuntimeEnvironment.getApplication()
        app.useDiscoveryWifi()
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
