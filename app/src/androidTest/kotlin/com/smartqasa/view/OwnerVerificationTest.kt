package com.smartqasa.view

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.pm.PackageManager
import androidx.test.platform.app.InstrumentationRegistry
import com.smartqasa.view.mobile.ManagedDevice
import com.smartqasa.view.mobile.ViewAdmin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Read-only acceptance check for fresh lab devices. Never assign ownership or invoke reboot. */
class OwnerVerificationTest {
    @Test fun freshEnrollment() {
        val expected = InstrumentationRegistry.getArguments().getString("expectedOwner")
        assumeTrue(expected == "true" || expected == "false")
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val manager = app.getSystemService(DevicePolicyManager::class.java)
        val owner = expected == "true"
        assertEquals(owner, manager.isDeviceOwnerApp(app.packageName))
        assertEquals(owner, manager.isAdminActive(ComponentName(app, ViewAdmin::class.java)))
        assertEquals(owner, ManagedDevice(app).isOwner())
        assertEquals(owner, ManagedDevice(app).canReboot())
        assertNull(SettingsStore(app).read())
        assertTrue(app.getSharedPreferences("tablet", 0).all.isEmpty())
        assertTrue(app.getSharedPreferences("alerts", 0).all.isEmpty())
        val home = ComponentName(app.packageName, app.packageName + ".Home")
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DEFAULT,
            app.packageManager.getComponentEnabledSetting(home))
    }
}
