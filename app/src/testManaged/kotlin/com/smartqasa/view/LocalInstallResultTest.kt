package com.smartqasa.view

import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Looper
import android.view.View
import androidx.appcompat.app.AlertDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.smartqasa.view.apps.showInstallResult
import com.smartqasa.view.kiosk.Protection
import com.smartqasa.view.kiosk.TabletApps
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37])
class LocalInstallResultTest {
    private val reader = "org.example.reader"
    private val launcher = ComponentName(reader, "$reader.Main")
    private var current = true
    private var settingsClosed = false
    private val AlertDialog.action get() = getButton(AlertDialog.BUTTON_POSITIVE)
    private val AlertDialog.back get() = getButton(AlertDialog.BUTTON_NEGATIVE)

    private fun withResult(installed: String? = reader, launchable: Boolean = true,
        test: MainActivity.(AlertDialog) -> Unit) {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup().windowFocusChanged(true)
        val host = controller.get()
        try {
            val packages = shadowOf(host.packageManager)
            val info = packages.addActivityIfNotPresent(launcher)
            info.enabled = true
            info.exported = true
            info.applicationInfo.enabled = true
            packages.addOrUpdateActivity(info)
            if (launchable) packages.addIntentFilterForActivity(launcher, IntentFilter(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_LAUNCHER)
            })
            val apps = TabletApps(host, Protection(host) {})
            val dialog = MaterialAlertDialogBuilder(host).setTitle(R.string.apk_section)
                .setNegativeButton(R.string.go_back, null).setPositiveButton(R.string.apk_install, null).show()
            dialog.action.isEnabled = false
            dialog.back.isEnabled = false
            dialog.showInstallResult(installed, apps, { current }) { settingsClosed = true }
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(dialog.isShowing && dialog.action.isEnabled)
            assertFalse(settingsClosed)
            assertNull(shadowOf(host).nextStartedActivity)
            host.test(dialog)
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse(dialog.isShowing)
            assertNull(shadowOf(host).nextStartedActivity)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test fun openStartsOnlyTheInstalledLauncherAfterATap() = withResult { dialog ->
        assertEquals(getString(R.string.apk_open), dialog.action.text.toString())
        dialog.action.performClick()
        val intent = assertNotNull(shadowOf(this).nextStartedActivity)
        assertEquals(launcher, intent.component)
        assertEquals(Intent.ACTION_MAIN, intent.action)
        assertTrue(intent.hasCategory(Intent.CATEGORY_LAUNCHER))
        assertTrue(settingsClosed)
    }

    @Test fun doneDismissesOnlyTheResult() = withResult { dialog ->
        assertEquals(View.VISIBLE, dialog.back.visibility)
        assertTrue(dialog.back.isEnabled)
        assertEquals(getString(R.string.apk_done), dialog.back.text.toString())
        dialog.back.performClick()
        assertFalse(settingsClosed)
    }

    @Test fun anExpiredPageCannotOpenTheAppOrCloseNewSettings() = withResult { dialog ->
        current = false
        dialog.action.performClick()
        assertFalse(settingsClosed)
    }

    @Test fun openRechecksWhetherTheLauncherIsStillAvailable() = withResult { dialog ->
        packageManager.setComponentEnabledSetting(launcher, PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            PackageManager.DONT_KILL_APP)
        dialog.action.performClick()
    }

    @Test fun aFailedInstallOffersOnlyCloseEvenWhenTheOldAppCanLaunch() = withResult(installed = null) { dialog ->
        assertEquals(View.GONE, dialog.back.visibility)
        assertEquals(getString(R.string.close), dialog.action.text.toString())
        dialog.action.performClick()
        assertFalse(settingsClosed)
    }

    @Test fun anAppWithoutALauncherOffersOnlyDone() = withResult(launchable = false) { dialog ->
        assertEquals(View.GONE, dialog.back.visibility)
        assertEquals(getString(R.string.apk_done), dialog.action.text.toString())
        dialog.action.performClick()
        assertFalse(settingsClosed)
    }
}
