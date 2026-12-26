package com.smartqasa.view.connection

import android.Manifest
import android.net.ConnectivityManager
import android.os.Build
import android.os.Looper
import android.view.View
import android.widget.EditText
import androidx.lifecycle.ViewModelProvider
import com.smartqasa.view.Configuration
import com.smartqasa.view.MainActivity
import com.smartqasa.view.Product
import com.smartqasa.view.R
import com.smartqasa.view.SettingsStore
import com.smartqasa.view.browser.Problem
import com.smartqasa.view.chooseSetting
import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.core.DisplayMode
import com.smartqasa.view.core.HomeNetwork
import com.smartqasa.view.openPhoneDrawer
import com.smartqasa.view.testPin
import com.smartqasa.view.unlockSettings
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37])
class InternalEditorPermissionTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val store get() = SettingsStore(app)
    private val local = "http://192.168.1.32:8123"
    private val display = DisplayMode(kiosk = Product.kiosk, keepAwake = false, brightness = 63)
    private val remote = checkNotNull(Dashboard.forSetup("https://home.example.org/portal"))
    private val wifi = checkNotNull(HomeNetwork.wifi("Home"))
    private val MainActivity.draft get() = ViewModelProvider(this)[SetupState::class.java]
    private fun MainActivity.tap(id: Int) = findViewById<View>(id).performClick()

    private fun editor(existing: Boolean = false): MainActivity {
        shadowOf(app.getSystemService(ConnectivityManager::class.java)).setActiveNetworkInfo(null)
        if (Build.VERSION.SDK_INT >= 37) shadowOf(app).denyPermissions(Manifest.permission.ACCESS_LOCAL_NETWORK)
        if (Build.VERSION.SDK_INT < 33)
            shadowOf(app).grantPermissions(app.packageName + ".DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
        store.save(Configuration(remote, display, "sealed", wifi, installId = "fixture",
            internalOrigin = if (existing) local else null))
        val screen = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        if (Product.kiosk) screen.unlockSettings() else screen.openPhoneDrawer()
        openConnectionInformation(remote.origin, "Home", if (existing) local else "Not set")
        chooseSetting(R.id.editInternal)
        assertEquals(Step.INTERNAL, screen.draft.step)
        assertEquals(if (existing) local else "", screen.findViewById<EditText>(R.id.internalUrl).text.toString())
        assertNull(shadowOf(screen).lastRequestedPermission)
        return screen
    }

    @Test fun onlyValidLocalSaveRequestsNearbyAccessAndDenialPreservesTheDraft() {
        val screen = editor()
        val field = screen.findViewById<EditText>(R.id.internalUrl)
        field.setText("http://outside.example.org")
        screen.tap(R.id.saveAddress)
        assertNull(shadowOf(screen).lastRequestedPermission)
        field.setText(local)
        assertNull(shadowOf(screen).lastRequestedPermission)
        screen.tap(R.id.saveAddress)
        val request = checkNotNull(shadowOf(screen).lastRequestedPermission)
        assertEquals(listOf(Manifest.permission.ACCESS_LOCAL_NETWORK), request.requestedPermissions.toList())
        assertEquals(local, screen.draft.localCandidate?.origin)
        assertTrue(screen.activityResultRegistry.dispatchResult(request.requestCode, false))
        assertEquals(Step.ERROR, screen.draft.step)
        assertEquals(Problem.PERMISSION, screen.draft.failure)
        assertNull(screen.draft.localCandidate)
        screen.tap(R.id.retry)
        assertEquals(Step.INTERNAL, screen.draft.step)
        assertEquals(local, screen.findViewById<EditText>(R.id.internalUrl).text.toString())
        assertNull(store.read()?.internalOrigin)
        assertEquals(remote.url, store.read()?.dashboard?.url)
    }

    @Test fun grantCannotApplyToAnotherRegistration() {
        val screen = editor()
        screen.findViewById<EditText>(R.id.internalUrl).setText(local)
        screen.tap(R.id.saveAddress)
        val request = checkNotNull(shadowOf(screen).lastRequestedPermission)
        store.save(checkNotNull(store.read()).copy(installId = "other"))
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_LOCAL_NETWORK)
        assertTrue(screen.activityResultRegistry.dispatchResult(request.requestCode, true))
        assertEquals(Step.ERROR, screen.draft.step)
        assertEquals(Problem.NETWORK, screen.draft.failure)
        assertEquals("other", store.read()?.installId)
        assertNull(store.read()?.internalOrigin)
    }

    @Test @Config(sdk = [31, 37])
    fun aGrantedOrOlderDeviceCompletesSaveWithoutAnotherTap() {
        // Reuse the same origin so no real Android Keystore is needed to reseal the test credential.
        val screen = editor(existing = true)
        screen.tap(R.id.saveAddress)
        val request = shadowOf(screen).lastRequestedPermission
        if (Build.VERSION.SDK_INT >= 37) {
            shadowOf(app).grantPermissions(Manifest.permission.ACCESS_LOCAL_NETWORK)
            assertTrue(screen.activityResultRegistry.dispatchResult(checkNotNull(request).requestCode, true))
        } else assertNull(request)
        for (attempt in 1..200) {
            shadowOf(Looper.getMainLooper()).idle()
            if (screen.draft.step != Step.CHECKING) break
            Thread.sleep(5)
        }
        assertNull(screen.draft.step)
        assertEquals(local, store.read()?.internalOrigin)
        assertEquals("fixture", store.read()?.installId)
        assertEquals(display, store.read()?.display)
        assertEquals(remote.url, store.read()?.dashboard?.url)
        assertEquals(wifi, store.read()?.network)
        if (Product.kiosk) assertTrue(screen.testPin(enroll = false).check("4792", 10))
        assertEquals(false, store.read()?.localAccess)
    }
}
