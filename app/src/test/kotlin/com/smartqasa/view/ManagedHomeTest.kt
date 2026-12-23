package com.smartqasa.view

import android.app.admin.DevicePolicyManager
import android.app.role.RoleManager
import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ResolveInfo
import com.smartqasa.view.kiosk.HomeApp
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowDevicePolicyManager
import org.robolectric.util.ReflectionHelpers
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37], shadows = [ManagedHomeTest.LauncherPolicy::class])
class ManagedHomeTest {
    @Implements(DevicePolicyManager::class)
    class LauncherPolicy : ShadowDevicePolicyManager() {
        var onPreference: ((ComponentName) -> Unit)? = null
        var assigned = 0
        var cleared = 0

        @Implementation
        override fun addPersistentPreferredActivity(
            admin: ComponentName, filter: IntentFilter, component: ComponentName,
        ) {
            assertEquals("com.smartqasa.view.mobile.ViewAdmin", admin.className)
            assertEquals(ComponentName(admin.packageName, admin.packageName + ".Home"), component)
            assertTrue(filter.hasAction(Intent.ACTION_MAIN))
            assertTrue(filter.hasCategory(Intent.CATEGORY_HOME))
            assertTrue(filter.hasCategory(Intent.CATEGORY_DEFAULT))
            assigned++
            onPreference?.invoke(component)
        }

        @Implementation
        override fun clearPackagePersistentPreferredActivities(admin: ComponentName, packageName: String) {
            assertEquals(admin.packageName, packageName)
            cleared++
        }
    }

    private fun testHome(owner: Boolean = true, test: suspend (MainActivity, HomeApp, LauncherPolicy) -> Unit) {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        val policy = shadowOf(activity.getSystemService(DevicePolicyManager::class.java)) as LauncherPolicy
        if (owner) {
            val admin = ComponentName(activity, "com.smartqasa.view.mobile.ViewAdmin")
            policy.setActiveAdmin(admin)
            policy.setDeviceOwner(admin)
        }
        val home = ReflectionHelpers.getField<HomeApp>(activity, "homeApp")
        try {
            runBlocking { test(activity, home, policy) }
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test fun noPolicyWithoutDeviceOwnership() = testHome(false) { _, home, policy ->
        assertFalse(home.useOnProtection)
        assertFalse(home.makeManagedHome())
        assertFalse(home.offered)
        assertEquals(0, policy.assigned)
    }

    @Test fun disabledPreferenceDoesNotChangeLauncher() {
        assumeTrue(Product.managed)
        testHome { _, home, policy ->
            assertTrue(home.useOnProtection)
            home.useOnProtection = false
            assertFalse(home.makeManagedHome())
            assertFalse(home.offered)
            assertEquals(0, policy.assigned)
        }
    }

    @Test fun persistentHomeIsVerifiedByResolutionEvenWithAnotherRoleHolder() {
        assumeTrue(Product.managed)
        testHome { activity, home, policy ->
            val roles = shadowOf(activity.getSystemService(RoleManager::class.java))
            roles.addAvailableRole(RoleManager.ROLE_HOME)
            val pm = shadowOf(activity.packageManager)
            policy.onPreference = { component ->
                assertTrue(home.offered)
                pm.addResolveInfoForIntent(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME),
                    ResolveInfo().also {
                        it.activityInfo = pm.addActivityIfNotPresent(component)
                        it.isDefault = true
                        it.priority = 100
                    })
            }
            assertTrue(home.makeManagedHome())
            assertTrue(home.managedHome)
            home.restore(null, true)
            assertTrue(home.isCurrent())
            assertTrue(home.makeManagedHome())
            assertEquals(1, policy.assigned)
            assertEquals(0, policy.cleared)
            assertTrue(home.releaseManagedHome())
            assertFalse(home.managedHome)
            assertTrue(home.releaseManagedHome())
            assertEquals(1, policy.cleared)
        }
    }

    @Test fun deniedAndUnverifiedAssignmentsDoNotClaimHome() {
        assumeTrue(Product.managed)
        testHome { activity, home, policy ->
            val pm = shadowOf(activity.packageManager)
            val other = ComponentName("other.launcher", "other.launcher.Home")
            pm.addResolveInfoForIntent(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME),
                ResolveInfo().also {
                    it.activityInfo = pm.addActivityIfNotPresent(other)
                    it.isDefault = true
                    it.priority = 100
                })
            policy.onPreference = { throw SecurityException() }
            assertFalse(home.makeManagedHome())
            assertEquals(0, policy.cleared)
            assertFalse(home.offered)
            policy.onPreference = null
            assertFalse(home.makeManagedHome())
            assertEquals(1, policy.cleared)
            assertFalse(home.managedHome)
            assertFalse(home.isCurrent())
        }
    }
}
