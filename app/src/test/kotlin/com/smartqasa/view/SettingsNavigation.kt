package com.smartqasa.view

import android.content.DialogInterface
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Looper
import android.view.View
import android.widget.EditText
import androidx.appcompat.app.AlertDialog
import com.smartqasa.view.kiosk.DeviceSettings
import com.smartqasa.view.kiosk.Protection
import com.smartqasa.view.kiosk.Verifier
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowCameraCharacteristics
import org.robolectric.shadows.ShadowNetworkCapabilities
import org.robolectric.util.ReflectionHelpers
import java.util.concurrent.TimeUnit
import kotlin.test.assertTrue

/** Exercise discovery on Wi-Fi without also granting local network access. */
internal fun Context.useDiscoveryWifi() {
    val manager = getSystemService(ConnectivityManager::class.java)
    val wifi = ShadowNetworkCapabilities.newInstance()
    shadowOf(wifi).addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
    shadowOf(manager).setNetworkCapabilities(checkNotNull(manager.activeNetwork), wifi)
}

internal fun Context.addFrontCamera() {
    shadowOf(packageManager).setSystemFeature(PackageManager.FEATURE_CAMERA_FRONT, true)
    val front = ShadowCameraCharacteristics.newCameraCharacteristics()
    shadowOf(front).set(CameraCharacteristics.LENS_FACING, CameraCharacteristics.LENS_FACING_FRONT)
    shadowOf(getSystemService(CameraManager::class.java)).addCamera("front", front)
}

// Robolectric has no Android Keystore. Keep the real enrollment, cooldown and dialog code.
internal fun MainActivity.testPin(enroll: Boolean = true): Verifier {
    val verifier = ReflectionHelpers.getField<Protection>(this, "protection").pin.verifier
    val fixture: (String, Boolean) -> String = { value, _ -> "fixture-$value" }
    ReflectionHelpers.setField(verifier, "tag", fixture)
    if (enroll && !verifier.enabled) check(verifier.set("4792", "1234567890123456"))
    return verifier
}

internal fun submitPin(value: String = "4792") {
    val prompt = ShadowDialog.getLatestDialog() as AlertDialog
    check(prompt.isShowing)
    prompt.findViewById<EditText>(R.id.kiosk_pin)?.setText(value)
    prompt.getButton(DialogInterface.BUTTON_POSITIVE).performClick()
    shadowOf(Looper.getMainLooper()).idle()
}

internal fun MainActivity.unlockSettings() {
    testPin()
    onBackPressedDispatcher.onBackPressed()
    submitPin()
}

internal fun settleDrawer() = shadowOf(Looper.getMainLooper()).idleFor(800, TimeUnit.MILLISECONDS)

internal fun settingsPage() = (ShadowDialog.getLatestDialog() as DeviceSettings).also { assertTrue(it.isShowing) }

internal fun chooseSetting(vararg ids: Int) {
    val page = settingsPage()
    ids.forEach { id ->
        val item = checkNotNull(page.findViewById<View>(id)) { "Missing setting " + page.context.resources.getResourceName(id) }
        assertTrue(item.isEnabled && item.isShown)
        item.performClick()
    }
}

internal fun MainActivity.openPhoneDrawer() {
    controls()
}
