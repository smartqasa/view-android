package com.smartqasa.view

import android.Manifest
import android.app.Activity
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import com.smartqasa.view.mobile.ManagedDevice
import com.smartqasa.view.mobile.ViewAdmin
import com.smartqasa.view.provisioning.ProvisioningActivity
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37])
class ProvisioningTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val admin get() = ComponentName(app, ViewAdmin::class.java)
    private val policy get() = shadowOf(app.getSystemService(DevicePolicyManager::class.java))
    private val full = DevicePolicyManager.PROVISIONING_MODE_FULLY_MANAGED_DEVICE
    private val profile = DevicePolicyManager.PROVISIONING_MODE_MANAGED_PROFILE
    private val choose = DevicePolicyManager.ACTION_GET_PROVISIONING_MODE
    private val finish = DevicePolicyManager.ACTION_ADMIN_POLICY_COMPLIANCE
    private val allowed = DevicePolicyManager.EXTRA_PROVISIONING_ALLOWED_PROVISIONING_MODES

    private fun invoke(intent: Intent): Pair<Int, Intent?> {
        val controller = Robolectric.buildActivity(ProvisioningActivity::class.java, intent).create()
        val activity = controller.get()
        assertTrue(activity.isFinishing)
        val shadow = shadowOf(activity)
        return (shadow.resultCode to shadow.resultIntent).also { controller.destroy() }
    }

    @Suppress("DEPRECATION")
    @Config(sdk = [29, 30, 31, 37])
    @Test fun onlyAdvertiseModeSelectionWhenAndroidSuppliesTheAllowedModes() {
        val pm = app.packageManager
        for (action in listOf(choose, finish)) {
            val resolved = pm.resolveActivity(Intent(action).setPackage(app.packageName),
                PackageManager.MATCH_DEFAULT_ONLY)
            if (android.os.Build.VERSION.SDK_INT < 31) {
                // Android 10/11 choose the built-in fully managed flow when these are absent.
                assertNull(resolved, action)
                continue
            }
            val result = checkNotNull(resolved).activityInfo
            assertEquals(ProvisioningActivity::class.java.name, result.name)
            assertTrue(result.exported)
            assertEquals(Manifest.permission.BIND_DEVICE_ADMIN, result.permission)
        }
        val info = pm.getReceiverInfo(admin, PackageManager.GET_META_DATA)
        assertTrue(info.enabled && info.exported)
        assertEquals(Manifest.permission.BIND_DEVICE_ADMIN, info.permission)
        assertEquals(R.xml.device_admin, info.metaData.getInt("android.app.device_admin"))
    }

    @Test fun requestsOnlyTheOfferedFullDeviceModeAndForwardsNothingElse() {
        val input = Intent(choose).putIntegerArrayListExtra(allowed, arrayListOf(profile, full))
            .putExtra("kiosk", true).putExtra("commands", true).putExtra("address", "https://ignored.invalid")
        val (result, answer) = invoke(input)
        assertEquals(Activity.RESULT_OK, result)
        val key = DevicePolicyManager.EXTRA_PROVISIONING_MODE
        assertEquals(setOf(key), answer?.extras?.keySet())
        assertEquals(full, answer?.getIntExtra(key, -1))
        assertFalse(ManagedDevice(app).isOwner())
        assertNull(SettingsStore(app).read())
    }

    @Test fun rejectsMissingMalformedOrProfileOnlyChoices() {
        for (input in listOf(Intent("unknown"), Intent(choose), Intent(choose).putExtra(allowed, "1"),
                Intent(choose).putIntegerArrayListExtra(allowed, arrayListOf()),
                Intent(choose).putIntegerArrayListExtra(allowed, arrayListOf(profile)))) {
            val (code, answer) = invoke(input)
            assertEquals(Activity.RESULT_CANCELED, code)
            assertNull(answer)
        }
    }

    @Test fun ordinaryAdminAndWorkProfileCannotReportComplianceOrReboot() {
        assertEquals(Activity.RESULT_CANCELED, invoke(Intent(finish)).first)
        policy.setActiveAdmin(admin)
        assertEquals(Activity.RESULT_CANCELED, invoke(Intent(finish)).first)
        policy.setProfileOwner(admin)
        assertEquals(Activity.RESULT_CANCELED, invoke(Intent(finish)).first)
        assertFalse(ManagedDevice(app).canReboot())
    }

    @Test fun verifiedOwnerCanCompleteSetupWithNoHomeOrPermissionsConfigured() {
        policy.setActiveAdmin(admin)
        policy.setDeviceOwner(admin)
        val (code, answer) = invoke(Intent(finish))
        assertEquals(Activity.RESULT_OK, code)
        assertNull(answer)
        assertTrue(ManagedDevice(app).canReboot())
        assertNull(SettingsStore(app).read())
        assertTrue(app.getSharedPreferences("tablet", 0).all.isEmpty())
        assertTrue(app.getSharedPreferences("alerts", 0).all.isEmpty())
    }
}
