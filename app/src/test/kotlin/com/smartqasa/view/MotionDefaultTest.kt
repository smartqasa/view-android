package com.smartqasa.view

import android.Manifest
import android.content.DialogInterface
import android.os.Looper
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.ViewModelProvider
import com.smartqasa.view.connection.SetupState
import com.smartqasa.view.connection.Step
import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.kiosk.KioskScreen
import org.junit.Assume.assumeTrue
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import org.robolectric.util.ReflectionHelpers
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31, 37])
class MotionDefaultTest {
    private val app get() = RuntimeEnvironment.getApplication()
    @org.junit.Before fun grantLegacyReceiverPermission() {
        if (android.os.Build.VERSION.SDK_INT < 33)
            shadowOf(app).grantPermissions(app.packageName + ".DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
    }
    private val MainActivity.displayState get() = ReflectionHelpers.getField<KioskScreen>(this, "screen")
    private val prompt get() = ShadowDialog.getLatestDialog() as AlertDialog
    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun finishSetup(): MainActivity {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val state = ViewModelProvider(activity)[SetupState::class.java]
        state.result = Configuration(checkNotNull(Dashboard.forSetup("https://home.example.org")), checkNotNull(state.mode))
        state.go(Step.DONE)
        idle()
        return activity
    }

    @Test fun selectedFrontCameraStillNeedsTheLocalChoiceAndAndroidPermission() {
        app.addFrontCamera()
        val activity = finishSetup()
        val screen = activity.displayState
        assertNull(shadowOf(activity).lastRequestedPermission)
        assertFalse(screen.prefs.contains("motion") || screen.motionReady)
        if (!Product.kiosk) {
            assertFalse(ShadowDialog.getLatestDialog()?.isShowing == true)
            return
        }

        val useCamera = prompt.getButton(DialogInterface.BUTTON_POSITIVE)
        assertEquals(activity.getString(R.string.allow_motion), useCamera.text.toString())
        assertTrue(useCamera.isSelected && useCamera.isFocusedByDefault)
        assertFalse(prompt.getButton(DialogInterface.BUTTON_NEGATIVE).isSelected)
        assertTrue(screen.useMotion)
        useCamera.performClick()
        idle()
        val request = checkNotNull(shadowOf(activity).lastRequestedPermission)
        assertEquals(listOf(Manifest.permission.CAMERA), request.requestedPermissions.toList())
        assertFalse(screen.motionReady)
        shadowOf(app).grantPermissions(Manifest.permission.CAMERA)
        assertFalse(screen.motionReady)
        assertTrue(activity.activityResultRegistry.dispatchResult(request.requestCode, true))
        idle()
        assertTrue(screen.useMotion && screen.motionReady)
        shadowOf(app).denyPermissions(Manifest.permission.CAMERA)
        assertFalse(screen.motionReady)
    }

    @Test fun denyingAndroidPermissionLeavesTapOnlyEvenAfterPermissionChanges() {
        assumeTrue(Product.kiosk)
        app.addFrontCamera()
        val activity = finishSetup()
        prompt.getButton(DialogInterface.BUTTON_POSITIVE).performClick()
        idle()
        val request = checkNotNull(shadowOf(activity).lastRequestedPermission)
        assertTrue(activity.activityResultRegistry.dispatchResult(request.requestCode, false))
        idle()
        shadowOf(app).grantPermissions(Manifest.permission.CAMERA)
        assertFalse(activity.displayState.useMotion || activity.displayState.motionReady)
    }

    @Test fun dismissingTheDisclosureWithPermissionAlreadyGrantedNeverEnablesMotion() {
        assumeTrue(Product.kiosk)
        app.addFrontCamera()
        shadowOf(app).grantPermissions(Manifest.permission.CAMERA)
        val activity = finishSetup()
        assertFalse(activity.displayState.motionReady)
        prompt.cancel()
        idle()
        assertFalse(activity.displayState.useMotion || activity.displayState.motionReady)
        assertNull(shadowOf(activity).lastRequestedPermission)
    }

    @Test fun missingFrontCameraNeverOffersOrRequestsAccess() {
        val activity = finishSetup()
        assertFalse(ShadowDialog.getLatestDialog()?.isShowing == true)
        assertNull(shadowOf(activity).lastRequestedPermission)
        assertFalse(activity.displayState.motionReady)
    }
}
