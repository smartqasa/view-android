package com.smartqasa.view

import android.app.Activity
import android.app.admin.DevicePolicyManager
import android.app.role.RoleManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.DialogInterface
import android.content.Intent
import android.net.ConnectivityManager
import android.os.Looper
import android.view.ViewGroup
import android.widget.CompoundButton
import androidx.appcompat.app.AlertDialog
import androidx.core.view.children
import androidx.lifecycle.ViewModelProvider
import com.smartqasa.view.connection.SetupState
import com.smartqasa.view.connection.Step
import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.core.DisplayMode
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
@Config(sdk = [31, 37])
class RecoveryDefaultsTest {
    private val app get() = RuntimeEnvironment.getApplication()
    @org.junit.Before fun grantLegacyReceiverPermission() {
        if (android.os.Build.VERSION.SDK_INT < 33)
            shadowOf(app).grantPermissions(app.packageName + ".DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
    }
    private val tablet get() = app.getSharedPreferences("tablet", 0)
    private val view get() = app.getSharedPreferences("view", 0)
    private val home = checkNotNull(Dashboard.forSetup("https://home.example.org/"))

    private fun provision() {
        val admin = ComponentName(app, "com.smartqasa.view.mobile.ViewAdmin")
        shadowOf(app.getSystemService(DevicePolicyManager::class.java)).apply {
            setActiveAdmin(admin)
            setDeviceOwner(admin)
        }
    }

    // Local recovery is independent of HA registration and the Managed access review.
    private fun completeDashboardSetup() {
        shadowOf(app.getSystemService(ConnectivityManager::class.java)).setActiveNetworkInfo(null)
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            ViewModelProvider(controller.get())[SetupState::class.java].apply {
                result = Configuration(home, DisplayMode(Product.kiosk), credential = "sealed")
                go(Step.DONE)
            }
            val saved = assertNotNull(SettingsStore(app).read())
            assertEquals(home.url, saved.dashboard.url)
            assertFalse(saved.registered || saved.controlsEnabled)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test fun firstTabletSetupEnablesBrowserRecoveryWithoutOwner() {
        completeDashboardSetup()
        assertEquals(Product.kiosk, tablet.getBoolean("recovery", false))
        assertFalse(tablet.contains("ownerRecovery"))
        assertFalse(tablet.contains("startOnBoot"))
    }

    @Test fun onlyManagedDeviceOwnerAlsoGetsRestartRecovery() {
        provision()
        completeDashboardSetup()
        assertEquals(Product.kiosk, tablet.getBoolean("recovery", false))
        assertEquals(Product.managed, tablet.getBoolean("ownerRecovery", false))
        assertEquals(Product.managed, tablet.getBoolean("startOnBoot", false))
    }

    @Test fun explicitOffIsNeverOverwritten() {
        provision()
        tablet.edit().putBoolean("recovery", false).putBoolean("ownerRecovery", false).commit()
        completeDashboardSetup()
        assertFalse(tablet.getBoolean("recovery", true))
        assertFalse(tablet.getBoolean("ownerRecovery", true))
        assertFalse(tablet.getBoolean("startOnBoot", false))
    }

    @Test fun missingLegacyChoicesStayOffAfterUpgradeAndReplacingTheHome() {
        provision()
        view.edit().putString("address", "https://old.example.org/").putBoolean("kiosk", Product.kiosk).commit()
        completeDashboardSetup()
        assertFalse(tablet.contains("recovery") || tablet.contains("ownerRecovery"))
        view.edit().clear().commit()
        completeDashboardSetup()
        assertFalse(tablet.contains("recovery") || tablet.contains("ownerRecovery"))
        assertFalse(tablet.contains("startOnBoot"))
    }

    @Test fun laterOwnershipAndReconfigurationDoNotUndoAnOptOut() {
        completeDashboardSetup()
        tablet.edit().putBoolean("recovery", false).commit()
        provision()
        completeDashboardSetup()
        assertFalse(tablet.getBoolean("recovery", true))
        assertFalse(tablet.contains("ownerRecovery"))
        assertFalse(tablet.contains("startOnBoot"))
    }

    @Test fun managedBootRespectsSavedSetupAndIsIndependentOfCrashRecovery() {
        org.junit.Assume.assumeTrue(Product.managed)
        val receiver = Class.forName("com.smartqasa.view.kiosk.RecoveryReceiver")
            .getDeclaredConstructor().newInstance() as BroadcastReceiver
        val shadow = shadowOf(app)
        fun launches(action: String): Boolean {
            shadow.clearNextStartedActivities()
            receiver.onReceive(app, Intent(action))
            return shadow.nextStartedActivity?.component?.className == MainActivity::class.java.name
        }
        val boot = Intent.ACTION_BOOT_COMPLETED
        val crash = "com.smartqasa.view.RECOVER"
        tablet.edit().putBoolean("startOnBoot", true).apply()
        assertFalse(launches(boot))
        provision()
        assertFalse(launches(boot))
        SettingsStore(app).save(Configuration(home, DisplayMode(kiosk = true)))
        assertTrue(launches(boot))
        assertFalse(launches(crash))
        tablet.edit().putBoolean("startOnBoot", false).putBoolean("ownerRecovery", true).apply()
        assertFalse(launches(boot))
        assertTrue(launches(crash))
        tablet.edit().remove("startOnBoot").apply()
        assertTrue(launches(boot))
        tablet.edit().putBoolean("ownerRecovery", false).apply()
        assertFalse(launches(boot))
    }

    @Test fun ownerCanChangeStartupWithoutChangingHomeOrRestartRecovery() {
        org.junit.Assume.assumeTrue(Product.managed)
        provision()
        SettingsStore(app).save(Configuration(home, DisplayMode(kiosk = true)))
        tablet.edit().putBoolean("ownerRecovery", true).apply()
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        activity.unlockSettings()
        chooseSetting(R.id.openSettings, R.id.kioskMode)
        val page = settingsPage()
        fun row(id: Int) = checkNotNull(page.findViewById<ViewGroup>(id))
        fun checked(id: Int) = row(id).children.filterIsInstance<CompoundButton>().single().isChecked
        assertTrue(checked(R.id.startOnBoot))
        chooseSetting(R.id.restartRecovery)
        (ShadowDialog.getLatestDialog() as AlertDialog).getButton(DialogInterface.BUTTON_POSITIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(tablet.getBoolean("ownerRecovery", true))
        assertTrue(tablet.getBoolean("startOnBoot", false))
        assertTrue(page.isShowing)
        row(R.id.startOnBoot).performClick()
        assertFalse(checked(R.id.startOnBoot))
        assertFalse(tablet.getBoolean("startOnBoot", true))
        row(R.id.startOnBoot).performClick()
        assertTrue(checked(R.id.startOnBoot))
        assertFalse(checked(R.id.restartRecovery))
        assertNull(shadowOf(activity).nextStartedActivityForResult)
        controller.pause().stop().destroy()
    }

    @Test fun disablingStartupWhenAlreadyHomeRequiresChangingTheAndroidHomeApp() {
        org.junit.Assume.assumeTrue(Product.managed)
        provision()
        SettingsStore(app).save(Configuration(home, DisplayMode(kiosk = true)))
        tablet.edit().putBoolean("startOnBoot", true).apply()
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        val roles = shadowOf(activity.getSystemService(RoleManager::class.java))
        roles.addAvailableRole(RoleManager.ROLE_HOME)
        fun pick(row: Int, choice: () -> Unit) {
            activity.unlockSettings()
            chooseSetting(R.id.openSettings, R.id.kioskMode, row)
            val picker = shadowOf(activity).nextStartedActivityForResult.intent
            choice()
            shadowOf(activity).receiveResult(picker, Activity.RESULT_CANCELED, Intent())
            shadowOf(Looper.getMainLooper()).idle()
        }
        pick(R.id.homeApp) { roles.addHeldRole(RoleManager.ROLE_HOME) }
        pick(R.id.startOnBoot) { /* Android Home picker cancelled */ }
        assertTrue(tablet.getBoolean("startOnBoot", false))
        pick(R.id.startOnBoot) {
            roles.removeHeldRole(RoleManager.ROLE_HOME)
            roles.addAvailableRole(RoleManager.ROLE_HOME)
        }
        assertFalse(tablet.getBoolean("startOnBoot", true))
        controller.pause().stop().destroy()
    }
}
