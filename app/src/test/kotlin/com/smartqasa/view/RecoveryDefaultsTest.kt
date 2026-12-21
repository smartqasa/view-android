package com.smartqasa.view

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.net.ConnectivityManager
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
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull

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
    }

    @Test fun onlyManagedDeviceOwnerAlsoGetsRestartRecovery() {
        provision()
        completeDashboardSetup()
        assertEquals(Product.kiosk, tablet.getBoolean("recovery", false))
        assertEquals(Product.managed, tablet.getBoolean("ownerRecovery", false))
    }

    @Test fun explicitOffIsNeverOverwritten() {
        provision()
        tablet.edit().putBoolean("recovery", false).putBoolean("ownerRecovery", false).commit()
        completeDashboardSetup()
        assertFalse(tablet.getBoolean("recovery", true))
        assertFalse(tablet.getBoolean("ownerRecovery", true))
    }

    @Test fun missingLegacyChoicesStayOffAfterUpgradeAndReplacingTheHome() {
        provision()
        view.edit().putString("address", "https://old.example.org/").putBoolean("kiosk", Product.kiosk).commit()
        completeDashboardSetup()
        assertFalse(tablet.contains("recovery") || tablet.contains("ownerRecovery"))
        view.edit().clear().commit()
        completeDashboardSetup()
        assertFalse(tablet.contains("recovery") || tablet.contains("ownerRecovery"))
    }

    @Test fun laterOwnershipAndReconfigurationDoNotUndoAnOptOut() {
        completeDashboardSetup()
        tablet.edit().putBoolean("recovery", false).commit()
        provision()
        completeDashboardSetup()
        assertFalse(tablet.getBoolean("recovery", true))
        assertFalse(tablet.contains("ownerRecovery"))
    }
}
