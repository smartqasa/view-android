package com.smartqasa.view

import android.Manifest
import android.app.Activity
import android.app.role.RoleManager
import android.content.ComponentName
import android.content.DialogInterface
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.content.res.Configuration as DeviceConfiguration
import android.graphics.Color
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Looper
import android.provider.Settings
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.graphics.ColorUtils
import com.google.android.material.button.MaterialButton
import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.core.DisplayMode
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import java.net.InetAddress
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotSame
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37])
class DeviceBehaviorTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val prefs get() = SettingsStore(app)
    private val home = checkNotNull(Dashboard.forSetup("https://home.example.org/portal"))
    private val alias get() = ComponentName(app, app.packageName + ".Home")
    private val enabled get() = app.packageManager.getComponentEnabledSetting(alias) ==
        PackageManager.COMPONENT_ENABLED_STATE_ENABLED

    private fun dialog() = ShadowDialog.getLatestDialog() as AlertDialog
    private fun MainActivity.control(id: Int) {
        unlockSettings()
        chooseSetting(R.id.openSettings, R.id.kioskMode, id)
    }

    private fun MainActivity.web() = findViewById<ViewGroup>(R.id.browser).getChildAt(0) as WebView
    private fun kiosk() = Robolectric.buildActivity(MainActivity::class.java).apply {
        prefs.save(Configuration(home, DisplayMode(kiosk = true, brightness = 50)))
        setup()
    }

    @Test
    @Config(sdk = [31, 37], qualifiers = "sw411dp-w915dp-h411dp-land")
    fun onlyPersonalViewRequestsPortraitOnPhones() {
        // Robolectric does not grant AndroidX's merged signature permission on Android 12.
        if (android.os.Build.VERSION.SDK_INT < 33)
            shadowOf(app).grantPermissions(app.packageName + ".DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val expected = if (Product.kiosk) ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        assertEquals(expected, controller.get().requestedOrientation)
        RuntimeEnvironment.setQualifiers("sw411dp-w411dp-h915dp-port")
        assertEquals(expected, controller.configurationChange().get().requestedOrientation)
    }

    @Test
    @Config(qualifiers = "sw600dp-w960dp-h600dp-land")
    fun tabletCanRotateAndFoldingReevaluatesPortraitOnTheSameActivity() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED, activity.requestedOrientation)
        RuntimeEnvironment.setQualifiers("sw411dp-w411dp-h915dp-port")
        assertSame(activity, controller.configurationChange().get())
        assertEquals(if (Product.kiosk) ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, activity.requestedOrientation)
        RuntimeEnvironment.setQualifiers("sw600dp-w960dp-h600dp-land")
        assertSame(activity, controller.configurationChange().get())
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED, activity.requestedOrientation)
    }

    @Test fun homeIsOptInAndCancellationWithdrawsTheAlias() {
        org.junit.Assume.assumeTrue(Product.kiosk)
        val screen = kiosk().get()
        assertFalse(enabled)
        val roles = screen.getSystemService(RoleManager::class.java)
        shadowOf(roles).addAvailableRole(RoleManager.ROLE_HOME)
        screen.control(R.id.startOnBoot)
        assertTrue(enabled)
        val chooser = shadowOf(screen).nextStartedActivityForResult.intent
        assertEquals(roles.createRequestRoleIntent(RoleManager.ROLE_HOME).action, chooser.action)
        shadowOf(screen).receiveResult(chooser, Activity.RESULT_CANCELED, Intent())
        assertFalse(enabled)
        assertTrue(checkNotNull(prefs.read()).display.kiosk)
    }

    @Test fun repeatedHomeReusesTheActivityAndReturnsOnlyToTheSavedDashboard() {
        org.junit.Assume.assumeTrue(Product.kiosk)
        val controller = kiosk()
        val screen = controller.get()
        val roles = shadowOf(screen.getSystemService(RoleManager::class.java))
        roles.addAvailableRole(RoleManager.ROLE_HOME)
        screen.control(R.id.startOnBoot)
        val request = shadowOf(screen).nextStartedActivityForResult.intent
        roles.addHeldRole(RoleManager.ROLE_HOME)
        shadowOf(screen).receiveResult(request, Activity.RESULT_OK, Intent())
        repeat(2) {
            val old = screen.web()
            controller.newIntent(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                .putExtra("url", "https://other.example.org"))
            assertSame(screen, controller.get())
            assertNotSame(old, screen.web())
            assertEquals(home.url, shadowOf(screen.web()).lastLoadedUrl)
            assertNull(shadowOf(screen).nextStartedActivityForResult)
        }
        screen.control(R.id.startOnBoot)
        shadowOf(Looper.getMainLooper()).idle()
        val settings = shadowOf(screen).nextStartedActivityForResult.intent
        assertEquals(Settings.ACTION_HOME_SETTINGS, settings.action)
        roles.removeHeldRole(RoleManager.ROLE_HOME)
        roles.addAvailableRole(RoleManager.ROLE_HOME)
        assertFalse(screen.getSystemService(RoleManager::class.java).isRoleHeld(RoleManager.ROLE_HOME))
        shadowOf(screen).receiveResult(settings, Activity.RESULT_CANCELED, Intent())
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(enabled)
        assertTrue(checkNotNull(prefs.read()).display.kiosk)
    }

    @Test fun unavailableRoleUsesAndroidSettingsWithoutChangingProduct() {
        org.junit.Assume.assumeTrue(Product.kiosk)
        // Robolectric has no system launcher installed by default.
        val systemHome = ComponentName("org.example.launcher", "org.example.launcher.Home")
        val packages = shadowOf(app.packageManager)
        val action = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val launcher = ResolveInfo().apply {
            activityInfo = packages.addActivityIfNotPresent(systemHome)
            priority = 100
            isDefault = true
        }
        packages.addResolveInfoForIntent(action, launcher)
        val screen = kiosk().get()
        screen.control(R.id.startOnBoot)
        val picker = shadowOf(screen).nextStartedActivityForResult.intent
        assertEquals(Settings.ACTION_HOME_SETTINGS, picker.action)
        assertEquals(systemHome, action.resolveActivity(app.packageManager))
        shadowOf(screen).receiveResult(picker, Activity.RESULT_CANCELED, Intent())
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(enabled)
        assertEquals(1, screen.findViewById<android.widget.LinearLayout>(R.id.dashboardRoot).childCount)
    }

    @Test fun emptySearchTimesOutAndManualEntryStaysAvailable() {
        app.useDiscoveryWifi()
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_LOCAL_NETWORK)
        val screen = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        screen.findViewById<View>(R.id.search).performClick()
        shadowOf(Looper.getMainLooper()).idleFor(6, TimeUnit.SECONDS)
        assertEquals(screen.getString(R.string.no_homes), screen.findViewById<TextView>(R.id.searchStatus).text)
        screen.findViewById<View>(R.id.manual).performClick()
        assertNotNull(screen.findViewById<EditText>(R.id.address))
    }

    @Test fun nsdResolvesPrivateAddressesAndRemovesLostHomesWithoutAutoConnecting() {
        app.useDiscoveryWifi()
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_LOCAL_NETWORK)
        val screen = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val nsd = shadowOf(app.getSystemService(NsdManager::class.java))
        screen.findViewById<View>(R.id.search).performClick()
        val type = "_home-assistant._tcp"
        val listener = checkNotNull(nsd.getDiscoveryListeners(type)).single()
        val service = NsdServiceInfo().apply {
            serviceName = "Nearby"
            serviceType = type
            hostAddresses = listOf(InetAddress.getByName("10.0.2.2"))
            port = 8123
        }
        listener.onServiceFound(service)
        shadowOf(Looper.getMainLooper()).idle()
        checkNotNull(nsd.getResolveListeners(service)).single().onServiceResolved(service)
        shadowOf(Looper.getMainLooper()).idle()
        val suggestions = screen.findViewById<ViewGroup>(R.id.homes)
        assertEquals(1, suggestions.childCount)
        assertEquals(View.GONE, suggestions.visibility)
        val sheet = ShadowDialog.getLatestDialog()
        assertTrue(sheet.isShowing)
        assertEquals("Nearby", sheet.findViewById<TextView>(R.id.homeName).text)
        assertEquals("http://10.0.2.2:8123", sheet.findViewById<TextView>(R.id.homeAddress).text)
        assertNotNull(sheet.findViewById<View>(R.id.connectHome))
        assertNull(prefs.read())
        sheet.dismiss()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(View.VISIBLE, suggestions.visibility)
        suggestions.getChildAt(0).performClick()
        val reopened = ShadowDialog.getLatestDialog()
        assertTrue(reopened.isShowing)
        listener.onServiceLost(service)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(0, suggestions.childCount)
        assertFalse(reopened.isShowing)
        assertNull(prefs.read())
    }

    @Test @Config(qualifiers = "night")
    fun setupAndRecoveryUsePortalColorsWhenTheDeviceChangesTheme() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val setup = controller.get()
        checkPalette(setup, false)
        val open = setup.findViewById<MaterialButton>(R.id.search)
        assertEquals(setup.getColor(R.color.accent), open.backgroundTintList?.defaultColor)
        assertEquals(setup.getColor(R.color.canvas), open.currentTextColor)

        shadowOf(app).denyPermissions(Manifest.permission.ACCESS_LOCAL_NETWORK)
        val local = checkNotNull(Dashboard.forSetup("http://homeassistant.local:8123"))
        prefs.save(Configuration(local, DisplayMode()))
        val recovery = Robolectric.buildActivity(MainActivity::class.java).setup()
        fun checkRecovery(screen: MainActivity, light: Boolean) {
            checkPalette(screen, light)
            val title = screen.findViewById<TextView>(R.id.problemTitle)
            assertEquals(screen.getString(R.string.permission_title), title.text)
            assertEquals(screen.getColor(R.color.error), title.currentTextColor)
            assertEquals(screen.getColor(R.color.accent),
                screen.findViewById<MaterialButton>(R.id.retry).backgroundTintList?.defaultColor)
            assertEquals(local.url, prefs.read()?.dashboard?.url)
        }
        checkRecovery(recovery.get(), false)
        RuntimeEnvironment.setQualifiers("+notnight")
        checkRecovery(recovery.configurationChange().get(), true)
    }

    @Test @Config(qualifiers = "notnight")
    fun changingThemeRecreatesKioskWithoutReplayingLaunchOrLosingTheHome() {
        val controller = kiosk()
        val day = controller.get()
        checkPalette(day, true)
        RuntimeEnvironment.setQualifiers("+night")
        val night = controller.configurationChange().get()
        checkPalette(night, false)
        assertEquals(0.5f, night.window.attributes.screenBrightness)
        assertEquals(1, night.findViewById<android.widget.LinearLayout>(R.id.dashboardRoot).childCount)
        assertEquals(home.url, shadowOf(night.web()).lastLoadedUrl)
        assertEquals(1, night.findViewById<ViewGroup>(android.R.id.content).childCount)
        assertTrue(checkNotNull(prefs.read()).display.kiosk)
    }

    private fun checkPalette(screen: MainActivity, light: Boolean) {
        val theme = TypedValue()
        assertTrue(screen.theme.resolveAttribute(android.R.attr.isLightTheme, theme, true))
        assertEquals(light, theme.data != 0)
        val base = screen.getColor(R.color.canvas)
        val ink = screen.getColor(R.color.ink)
        assertEquals(light, Color.red(base) > 128)
        val accent = screen.getColor(R.color.accent)
        val selected = screen.getColor(R.color.raised)
        assertEquals(Color.parseColor(if (light) "#F2F0EB" else "#111111"), base)
        assertEquals(Color.parseColor(if (light) "#845D20" else "#D0B27C"), accent)
        assertEquals(Color.parseColor(if (light) "#252828" else "#F1EEE8"), ink)
        assertTrue(ColorUtils.calculateContrast(accent, selected) >= 4.5)
        for (color in listOf(R.color.accent, R.color.secondary_text, R.color.error, R.color.warning)) {
            assertTrue(ColorUtils.calculateContrast(screen.getColor(color), base) >= 4.5)
        }
        assertTrue(ColorUtils.calculateContrast(ink, base) > 7)
        val night = screen.resources.configuration.uiMode and DeviceConfiguration.UI_MODE_NIGHT_MASK
        assertEquals(!light, night == DeviceConfiguration.UI_MODE_NIGHT_YES)
    }
}
