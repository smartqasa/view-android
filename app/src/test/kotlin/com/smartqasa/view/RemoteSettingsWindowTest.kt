package com.smartqasa.view

import android.Manifest
import android.app.KeyguardManager
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.os.Build
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import androidx.core.view.descendants
import androidx.lifecycle.lifecycleScope
import com.google.android.material.materialswitch.MaterialSwitch
import com.smartqasa.view.browser.DashboardSurface
import com.smartqasa.view.connection.Session
import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.core.DisplayMode
import com.smartqasa.view.kiosk.DeviceSettings
import com.smartqasa.view.kiosk.Levels
import com.smartqasa.view.kiosk.Sound
import com.smartqasa.view.mobile.Command
import com.smartqasa.view.mobile.Delivery
import com.smartqasa.view.mobile.ViewClient
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowViewRootImpl
import org.robolectric.util.ReflectionHelpers
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31, 37])
class RemoteSettingsWindowTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val store get() = SettingsStore(app)
    private val site = checkNotNull(Dashboard.forSetup("https://home.example.org/smartqasa-portal"))
    private val home = Configuration(site, DisplayMode(kiosk = true, brightness = 63, keepAwake = false),
        "fixture", installId = "tablet", reports = true, commands = true, remoteDisplay = true,
        remoteAudio = true, remoteUpdates = true)
    private val saved get() = checkNotNull(store.read())
    private var sequence = 0

    // Android moves window focus to the dialog, while MainActivity stays RESUMED.
    private fun DeviceSettings.focus(active: Boolean) {
        val decor = checkNotNull(window).decorView
        // Robolectric does not publish window visibility on secondary ViewRootImpls.
        val attachment = ReflectionHelpers.getField<Any>(decor, "mAttachInfo")
        ReflectionHelpers.setField(attachment, "mWindowVisibility", View.VISIBLE)
        val root = ReflectionHelpers.callInstanceMethod<Any>(decor, "getViewRootImpl")
        Shadow.extract<ShadowViewRootImpl>(root).callWindowFocusChanged(active)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(active, decor.hasWindowFocus())
    }

    private fun MainActivity.send(command: String, value: Int? = null, channel: String? = null) {
        val client = ReflectionHelpers.callInstanceMethod<ViewClient>(this, "getClient")
        val live = saved
        val session = Session.forDelivery(client.routes, live, site) {}
        val packet = JSONObject().put("kind", "command").put("message", "view_maintenance")
            .put("data", JSONObject().put("command", command).put("value", value).put("channel", channel)
                .put("request_id", "settings_${++sequence}").put("issued_at", Instant.now().epochSecond))
        runBlocking { client.handle(packet, live, session, negotiated = true) }
    }

    private fun unlocked(checks: MainActivity.(DeviceSettings) -> Unit) {
        assumeTrue(Product.kiosk)
        if (Build.VERSION.SDK_INT < 33)
            shadowOf(app).grantPermissions(app.packageName + ".DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
        // Start unregistered, without a real subscription, updater or credentials.
        store.save(home.copy(credential = null, installId = null, remoteUpdates = false))
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup().windowFocusChanged(true)
        val host = controller.get()
        try {
            host.testPin()
            host.controls()
            controller.windowFocusChanged(false)
            submitPin()
            val page = settingsPage()
            val web = host.findViewById<ViewGroup>(R.id.browser).getChildAt(0) as WebView
            host.findViewById<View>(R.id.loading).visibility = View.GONE
            val surface = DashboardSurface(web, host.lifecycleScope, site, { false }, {}, {})
            ReflectionHelpers.setField(surface, "dashboardVisible", true)
            ReflectionHelpers.setField(host, "surface", surface)
            ReflectionHelpers.setField(host, "authenticatedPage", web)
            store.save(home)
            ReflectionHelpers.setField(host, "config", home)
            ReflectionHelpers.setStaticField(Delivery::class.java, "connected", true)
            page.focus(true)
            assertFalse(host.hasWindowFocus())
            host.checks(page)
        } finally {
            ReflectionHelpers.setStaticField(Delivery::class.java, "connected", false)
            controller.pause().stop().destroy()
        }
    }

    @Test fun reversibleSettingsRefreshOpenRowsAndBothWindowsWithoutReusingOldCallbacks() = unlocked { page ->
        chooseSetting(R.id.openSettings, R.id.deviceControls)
        val old = checkNotNull(page.findViewById<View>(R.id.keepAwake))
        send("brightness", 37)
        assertEquals(37, saved.display.brightness)
        assertEquals(0.37f, window.attributes.screenBrightness)
        assertEquals(0.37f, page.window!!.attributes.screenBrightness)
        assertTrue(page.findViewById<View>(R.id.brightnessSetting)!!.contentDescription.contains("37%"))
        old.performClick()
        assertFalse(saved.display.keepAwake)
        assertEquals(37, saved.display.brightness)
        send("keep_awake", 1)
        assertTrue(saved.display.keepAwake)
        assertTrue(page.findViewById<ViewGroup>(R.id.keepAwake)!!.descendants.filterIsInstance<MaterialSwitch>()
            .single().isChecked)
        send("volume", 40, "media")
        val levels = checkNotNull(Levels(this).read(Sound.MEDIA))
        assertEquals(levels.index(40), levels.current)
        send("browser_recovery", 1)
        assertTrue(getSharedPreferences("tablet", 0).getBoolean("recovery", false))
        chooseSetting(R.id.keepAwake)
        assertFalse(saved.display.keepAwake)
        assertEquals(37, saved.display.brightness)
        assertTrue(page.isShowing)
    }

    @Test fun onlyReversibleCommandsQualifyAndAnyChildPromptLockOrMissingAuthenticationBlocksThem() =
        unlocked { page ->
            val allowed = setOf(Command.BRIGHTNESS, Command.VOLUME, Command.KEEP_AWAKE, Command.BROWSER_RECOVERY,
                Command.OVERNIGHT_ON, Command.OVERNIGHT_OFF)
            for (command in Command.entries) {
                assertEquals(command in allowed, ReflectionHelpers.callInstanceMethod<Boolean>(this,
                    "maintenanceFocused", ReflectionHelpers.ClassParameter.from(Command::class.java, command)),
                    command.name)
            }
            chooseSetting(R.id.openSettings, R.id.deviceControls, R.id.brightnessSetting)
            page.focus(false)
            send("brightness", 21)
            assertEquals(63, saved.display.brightness)
            ShadowDialog.getLatestDialog().dismiss()
            page.focus(true)
            val lock = getSystemService(KeyguardManager::class.java)
            shadowOf(lock).setIsDeviceLocked(true)
            send("brightness", 22)
            assertEquals(63, saved.display.brightness)
            shadowOf(lock).setIsDeviceLocked(false)
            send("brightness", 23)
            assertEquals(23, saved.display.brightness)
            val web = ReflectionHelpers.getField<WebView>(this, "web")
            web.loadUrl(site.origin + "/auth/authorize")
            send("brightness", 24)
            assertEquals(23, saved.display.brightness)
            web.loadUrl(site.url)
            ReflectionHelpers.setField(this, "authenticatedPage", null)
            send("brightness", 25)
            assertEquals(23, saved.display.brightness)
        }

    @Test fun closedDrawerOrPinPromptCannotSubstituteForLostWindowFocus() = unlocked { page ->
        send("brightness", 48)
        assertEquals(48, saved.display.brightness)
        page.dismiss()
        send("brightness", 64)
        assertEquals(48, saved.display.brightness)
        controls()
        assertTrue(ShadowDialog.getLatestDialog().isShowing)
        send("brightness", 66)
        assertEquals(48, saved.display.brightness)
    }

    @Test fun managedAutomaticScheduleRefreshesInPlace() {
        assumeTrue(Product.managed)
        unlocked { page ->
            val admin = ComponentName(this, "com.smartqasa.view.mobile.ViewAdmin")
            shadowOf(getSystemService(DevicePolicyManager::class.java)).apply {
                setActiveAdmin(admin)
                setDeviceOwner(admin)
            }
            // An existing pending session suppresses the asynchronous network check.
            getSharedPreferences("view_updates", 0).edit().putInt("session", 100)
                .putLong("submitted", System.currentTimeMillis()).apply()
            page.refresh()
            chooseSetting(R.id.openSettings, R.id.viewUpdates)
            for (enabled in listOf(true, false)) {
                send(if (enabled) "overnight_on" else "overnight_off")
                assertEquals(enabled, saved.overnight)
                val toggles = (page.window!!.decorView as ViewGroup).descendants.filterIsInstance<MaterialSwitch>()
                assertEquals(enabled, toggles.first().isChecked)
                assertTrue(saved.remoteUpdates && page.isShowing)
            }
        }
    }
}
