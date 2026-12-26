package com.smartqasa.view

import android.Manifest
import android.app.ActivityManager
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Looper
import android.view.ViewGroup
import android.webkit.WebView
import androidx.webkit.ScriptHandler
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.smartqasa.view.connection.Session
import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.core.DisplayMode
import com.smartqasa.view.core.HomeNetwork
import com.smartqasa.view.kiosk.Protection
import com.smartqasa.view.mobile.Delivery
import com.smartqasa.view.mobile.ViewClient
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowNetworkCapabilities
import org.robolectric.util.ReflectionHelpers
import java.time.Instant
import kotlin.test.*

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31, 37], instrumentedPackages = ["androidx.webkit"],
    shadows = [RemoteRestartTest.Features::class, RemoteRestartTest.WebKit::class])
class RemoteRestartTest {
    // Robolectric has no Chromium provider for the authenticated dashboard's two bridge calls.
    @Implements(WebViewFeature::class, isInAndroidSdk = false)
    class Features {
        companion object {
            @JvmStatic @Implementation fun isFeatureSupported(feature: String) =
                feature == WebViewFeature.WEB_MESSAGE_LISTENER || feature == WebViewFeature.DOCUMENT_START_SCRIPT
        }
    }

    @Implements(WebViewCompat::class, isInAndroidSdk = false)
    class WebKit {
        companion object {
            @JvmStatic @Implementation fun addWebMessageListener(view: WebView, name: String, origins: Set<String>,
                listener: WebViewCompat.WebMessageListener) = Unit
            @JvmStatic @Implementation fun addDocumentStartJavaScript(view: WebView, script: String,
                origins: Set<String>): ScriptHandler = ScriptHandler {}
        }
    }

    private val app get() = RuntimeEnvironment.getApplication()
    private val store get() = SettingsStore(app)
    private val admin get() = ComponentName(app, "com.smartqasa.view.mobile.ViewAdmin")
    private val site = checkNotNull(Dashboard.forSetup("http://127.0.0.1:1/smartqasa-portal"))
    private val home = Configuration(site, DisplayMode(kiosk = true, brightness = 63), "fixture",
        HomeNetwork.ETHERNET, installId = "tablet", reports = true, commands = true, localAccess = true)
    private val MainActivity.lock get() = ReflectionHelpers.getField<Protection>(this, "protection").lock
    private val MainActivity.browser get() = findViewById<ViewGroup>(R.id.browser).getChildAt(0) as WebView

    private fun launch() = run {
        if (Build.VERSION.SDK_INT >= 37) shadowOf(app).grantPermissions(Manifest.permission.ACCESS_LOCAL_NETWORK)
        if (Build.VERSION.SDK_INT < 33)
            shadowOf(app).grantPermissions(app.packageName + ".DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
        val network = app.getSystemService(ConnectivityManager::class.java)
        val caps = ShadowNetworkCapabilities.newInstance()
        shadowOf(caps).addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
        shadowOf(network).setNetworkCapabilities(checkNotNull(network.activeNetwork), caps)
        store.save(home.copy(credential = null, installId = null))
        Robolectric.buildActivity(MainActivity::class.java).setup().windowFocusChanged(true)
    }

    private fun MainActivity.request(action: String, saved: Configuration = home): String? {
        store.save(saved)
        ReflectionHelpers.setField(this, "config", saved)
        val client = ReflectionHelpers.callInstanceMethod<ViewClient>(this, "getClient")
        val session = Session.forDelivery(client.routes, saved, site) {}
        val command = JSONObject("""{"kind":"command","message":"view_maintenance","data":{
            "command":"$action","request_id":"test-$action","issued_at":${Instant.now().epochSecond}}}""")
        ReflectionHelpers.setStaticField(Delivery::class.java, "connected", true)
        try {
            runBlocking { client.handle(command, saved, session, negotiated = true) }
        } finally {
            ReflectionHelpers.setStaticField(Delivery::class.java, "connected", false)
        }
        return app.getSharedPreferences("maintenance", 0).getString("outcome", null)
    }

    @Test fun cacheClearReloadsTheSameDashboardAndKeepsItsRegistration() {
        val controller = launch()
        try {
            val host = controller.get()
            val view = host.browser
            val shadow = shadowOf(view)
            val reloads = shadow.reloadInvocations
            assertNull(host.request("clear_cache", home.copy(commands = false)))
            assertFalse(shadow.wasClearCacheCalled())
            assertEquals("clear cache · cleared", host.request("clear_cache"))
            assertTrue(shadow.wasClearCacheCalled() && shadow.didClearCacheIncludeDiskFiles())
            assertEquals(reloads + 1, shadow.reloadInvocations)
            assertSame(view, host.browser)
            assertEquals(home.installId, store.read()?.installId)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Implements(DevicePolicyManager::class)
    class TestPolicy : org.robolectric.shadows.ShadowDevicePolicyManager() {
        val requests = mutableListOf<ComponentName>()
        @Implementation fun reboot(who: ComponentName) { requests.add(who) }
    }

    @Test @Config(shadows = [TestPolicy::class])
    fun rebootTargetsTheAdministratorOnlyOnceWithIndependentPermission() {
        val controller = launch()
        try {
            val host = controller.get()
            val policy = shadowOf(host.getSystemService(DevicePolicyManager::class.java)) as TestPolicy
            policy.setActiveAdmin(admin)
            policy.setDeviceOwner(admin)
            assertNull(host.request("reboot"))
            assertTrue(policy.requests.isEmpty())
            val granted = home.copy(commands = false, remoteReboot = true)
            assertEquals("reboot · requested", host.request("reboot", granted))
            host.request("reboot", granted)
            assertEquals(listOf(admin), policy.requests)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test fun restartRebuildsTheDashboardInsideTheOwnerTaskWithoutClearingIt() {
        val controller = launch()
        val before = controller.get()
        val browser = before.browser
        before.testPin()
        val policy = before.getSystemService(DevicePolicyManager::class.java)
        shadowOf(policy).setActiveAdmin(admin)
        shadowOf(policy).setDeviceOwner(admin)
        val flags = DevicePolicyManager.LOCK_TASK_FEATURE_BLOCK_ACTIVITY_START_IN_TASK
        policy.setLockTaskFeatures(admin, flags)
        policy.setLockTaskPackages(admin, arrayOf(app.packageName))
        val journal = app.getSharedPreferences("tablet", 0)
        journal.edit().putBoolean("managed", true).putInt("lockFeatures", 0)
            .putStringSet("lockPackages", setOf("previous")).apply()
        val tasks = before.getSystemService(ActivityManager::class.java)
        shadowOf(tasks).setLockTaskModeState(ActivityManager.LOCK_TASK_MODE_LOCKED)
        assertTrue(before.lock.active)
        assertEquals("restart · requested", before.request("restart"))
        shadowOf(Looper.getMainLooper()).idle()
        val after = controller.get()
        assertNotSame(before, after)
        assertTrue(before.isDestroyed)
        assertNull(shadowOf(before).nextStartedActivity)
        assertNotSame(browser, after.browser)
        assertEquals(site.forFrontend(), shadowOf(after.browser).lastLoadedUrl)
        assertEquals(ActivityManager.LOCK_TASK_MODE_LOCKED, tasks.lockTaskModeState)
        assertTrue(after.lock.active)
        assertEquals(setOf("previous"), journal.getStringSet("lockPackages", null))
        assertEquals(flags, policy.getLockTaskFeatures(admin))
        assertEquals(listOf(app.packageName), policy.getLockTaskPackages(admin).toList())
        assertEquals(home.installId, store.read()?.installId)
        assertEquals(home.display, store.read()?.display)
        assertTrue(after.testPin(enroll = false).enabled)
        controller.pause().stop().destroy()
    }

    @Test fun foreignLockCannotBeRestarted() {
        val controller = launch()
        val activity = controller.get()
        shadowOf(activity.getSystemService(ActivityManager::class.java))
            .setLockTaskModeState(ActivityManager.LOCK_TASK_MODE_LOCKED)
        assertEquals("restart · unsupported", activity.request("restart"))
        shadowOf(Looper.getMainLooper()).idle()
        assertSame(activity, controller.get())
        assertNull(shadowOf(activity).nextStartedActivity)
        controller.pause().stop().destroy()
    }

    @Test fun restartStillNeedsRemoteMaintenance() {
        val controller = launch()
        val activity = controller.get()
        assertNull(activity.request("restart", home.copy(commands = false)))
        shadowOf(Looper.getMainLooper()).idle()
        assertSame(activity, controller.get())
        assertNull(shadowOf(activity).nextStartedActivity)
        controller.pause().stop().destroy()
    }
}
