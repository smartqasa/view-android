package com.smartqasa.view

import android.app.Activity
import android.app.role.RoleManager
import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.core.DisplayMode
import org.junit.Assume.assumeTrue
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowActivity
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37], shadows = [ExitViewTest.TaskActivity::class])
class ExitViewTest {
    // Robolectric normally treats finish(), finishAffinity() and finishAndRemoveTask() alike.
    @Implements(Activity::class)
    class TaskActivity : ShadowActivity() {
        var removals = 0

        @Implementation
        override fun finishAndRemoveTask() {
            removals++
            super.finishAndRemoveTask()
        }
    }

    private val app get() = RuntimeEnvironment.getApplication()
    private val launcher = ComponentName("org.example.launcher", "org.example.launcher.Home")

    private fun exitFromDrawer(asHome: Boolean) {
        shadowOf(app.getSystemService(ConnectivityManager::class.java)).setActiveNetworkInfo(null)
        val packages = shadowOf(app.packageManager)
        val info = packages.addActivityIfNotPresent(launcher)
        info.enabled = true
        info.exported = true
        info.applicationInfo.enabled = true
        info.applicationInfo.flags = info.applicationInfo.flags or ApplicationInfo.FLAG_SYSTEM
        packages.addOrUpdateActivity(info)
        packages.addIntentFilterForActivity(launcher, IntentFilter(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_HOME)
            addCategory(Intent.CATEGORY_DEFAULT)
        })

        val store = SettingsStore(app)
        val dashboard = checkNotNull(Dashboard.forSetup("https://home.example.org/smartqasa-portal"))
        val display = DisplayMode(Product.kiosk, keepAwake = false, brightness = 57)
        store.save(Configuration(dashboard, display, "sealed", installId = "fixture", reports = true))
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val screen = controller.get()
        val alias = ComponentName(app, app.packageName + ".Home")
        val roles = screen.getSystemService(RoleManager::class.java)
        try {
            if (asHome) {
                app.packageManager.setComponentEnabledSetting(alias,
                    PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP)
                shadowOf(roles).addAvailableRole(RoleManager.ROLE_HOME)
                shadowOf(roles).addHeldRole(RoleManager.ROLE_HOME)
            }
            if (Product.kiosk) screen.unlockSettings() else screen.openPhoneDrawer()
            val drawer = settingsPage()
            assertFalse(screen.isFinishing)
            chooseSetting(R.id.exitView)
            settleDrawer()
            assertFalse(drawer.isShowing)
            assertTrue(screen.isFinishing)
            assertEquals(1, (shadowOf(screen) as TaskActivity).removals)
            if (asHome) {
                val intent = assertNotNull(shadowOf(screen).nextStartedActivity)
                assertEquals(launcher, intent.component)
                assertEquals(Intent.ACTION_MAIN, intent.action)
                assertTrue(intent.hasCategory(Intent.CATEGORY_HOME))
                assertTrue(intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
                assertTrue(roles.isRoleHeld(RoleManager.ROLE_HOME))
                assertEquals(PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                    app.packageManager.getComponentEnabledSetting(alias))
            }
            assertNull(shadowOf(screen).nextStartedActivity)
            if (Product.kiosk) assertTrue(screen.testPin(enroll = false).enabled)
        } finally {
            controller.pause().stop().destroy()
        }
        val saved = assertNotNull(store.read())
        assertEquals(dashboard.url, saved.dashboard.url)
        assertEquals(display, saved.display)
        assertEquals("fixture", saved.installId)
        assertEquals("sealed", saved.credential)
        assertTrue(saved.reports)
    }

    @Test fun exitRemovesOnlyViewAndPreservesSettingsAndRegistration() = exitFromDrawer(asHome = false)

    @Test fun exitAsHomeOpensTheOtherLauncherOnceAndPreservesTheHomeRole() {
        assumeTrue(Product.kiosk)
        exitFromDrawer(asHome = true)
    }
}
