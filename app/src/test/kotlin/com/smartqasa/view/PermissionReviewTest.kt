package com.smartqasa.view

import android.Manifest.permission
import android.content.pm.PackageManager
import android.os.Build
import android.view.View
import com.smartqasa.view.kiosk.DeviceSettings
import com.smartqasa.view.kiosk.PermissionReview
import org.junit.Assume.assumeTrue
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
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37])
class PermissionReviewTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private var settingsOpened = 0
    private var refreshed = 0

    private fun drawer(camera: Boolean = true, microphone: Boolean = true,
        test: (MainActivity, DeviceSettings, PermissionReview) -> Unit) {
        assumeTrue(Product.kiosk)
        if (Build.VERSION.SDK_INT < 33)
            shadowOf(app).grantPermissions(app.packageName + ".DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
        val hardware = shadowOf(app.packageManager)
        hardware.setSystemFeature(PackageManager.FEATURE_MICROPHONE, microphone)
        hardware.setSystemFeature(PackageManager.FEATURE_LOCATION, true)
        val controller = Robolectric.buildActivity(MainActivity::class.java).create()
        val host = controller.get()
        lateinit var page: DeviceSettings
        val review = PermissionReview(host, { settingsOpened++ }, { refreshed++; page.refresh() }) { camera }
        controller.start().resume().visible()
        page = DeviceSettings(host, true) {
            category(R.string.permission_review, R.string.permission_review_summary, R.drawable.ic_lock,
                R.id.permissionReview) { review.render(this) }
        }
        page.show()
        page.openSetting(R.id.permissionReview)
        try {
            test(host, page, review)
        } finally {
            page.dismiss()
            controller.pause().stop().destroy()
        }
    }

    @Test fun requestAllSkipsExistingAccessAndNeverRequestsBackgroundOrRemoteControls() {
        shadowOf(app).grantPermissions(permission.POST_NOTIFICATIONS)
        drawer { host, page, review ->
            assertNull(shadowOf(host).lastRequestedPermission)
            checkNotNull(page.findViewById<View>(R.id.requestAllPermissions)).performClick()
            val prompt = checkNotNull(shadowOf(host).lastRequestedPermission)
            assertEquals(listOf(permission.RECORD_AUDIO, permission.CAMERA, permission.ACCESS_LOCAL_NETWORK,
                permission.ACCESS_COARSE_LOCATION, permission.ACCESS_FINE_LOCATION), prompt.requestedPermissions.toList())
            assertTrue(review.requesting)
            shadowOf(app).grantPermissions(*prompt.requestedPermissions)
            host.onRequestPermissionsResult(prompt.requestCode, prompt.requestedPermissions,
                IntArray(prompt.requestedPermissions.size) { PackageManager.PERMISSION_GRANTED })
            assertFalse(review.requesting)
            assertEquals(1, refreshed)
            assertEquals(0, settingsOpened)
            assertNull(page.findViewById<View>(R.id.requestAllPermissions))
            assertNotNull(page.findViewById<View>(R.id.permissionAppSettings))
        }
    }

    @Test fun individualMicrophoneDenialDoesNotLeaveViewUntilAnExplicitSettingsTap() {
        drawer { host, page, review ->
            checkNotNull(page.findViewById<View>(R.id.permissionMicrophone)).performClick()
            val prompt = checkNotNull(shadowOf(host).lastRequestedPermission)
            assertEquals(listOf(permission.RECORD_AUDIO), prompt.requestedPermissions.toList())
            host.onRequestPermissionsResult(prompt.requestCode, prompt.requestedPermissions,
                intArrayOf(PackageManager.PERMISSION_DENIED))
            assertFalse(review.requesting)
            assertEquals(0, settingsOpened)
            checkNotNull(page.findViewById<View>(R.id.permissionAppSettings)).performClick()
            assertEquals(1, settingsOpened)
        }
    }

    @Test @Config(sdk = [31, 35, 37])
    fun reviewSkipsUnavailableHardwareAndRespectsApproximateLocation() {
        shadowOf(app).grantPermissions(permission.ACCESS_COARSE_LOCATION)
        drawer(camera = false, microphone = false) { host, page, _ ->
            assertNull(page.findViewById<View>(R.id.permissionMicrophone))
            assertNull(page.findViewById<View>(R.id.permissionCamera))
            val expected = buildList {
                if (Build.VERSION.SDK_INT >= 33) add(permission.POST_NOTIFICATIONS)
                if (Build.VERSION.SDK_INT >= 37) add(permission.ACCESS_LOCAL_NETWORK)
            }
            if (expected.isEmpty()) {
                assertNull(page.findViewById<View>(R.id.requestAllPermissions))
            } else {
                checkNotNull(page.findViewById<View>(R.id.requestAllPermissions)).performClick()
                assertEquals(expected, shadowOf(host).lastRequestedPermission.requestedPermissions.toList())
            }
        }
    }

    @Test fun expiredDrawerCannotReopenSettingsOrActOnALatePermissionResult() {
        drawer { host, page, review ->
            val staleLink = checkNotNull(page.findViewById<View>(R.id.permissionAppSettings))
            checkNotNull(page.findViewById<View>(R.id.permissionMicrophone)).performClick()
            val prompt = checkNotNull(shadowOf(host).lastRequestedPermission)
            review.cancel()
            page.dismiss()
            staleLink.performClick()
            host.onRequestPermissionsResult(prompt.requestCode, prompt.requestedPermissions,
                intArrayOf(PackageManager.PERMISSION_DENIED))
            assertFalse(review.requesting)
            assertEquals(0, settingsOpened)
            assertEquals(0, refreshed)
        }
    }
}
