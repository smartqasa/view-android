package com.smartqasa.view

import android.net.ConnectivityManager
import android.os.Build
import android.provider.Settings
import android.view.View
import android.widget.EditText
import androidx.lifecycle.ViewModelProvider
import com.smartqasa.view.browser.Problem
import com.smartqasa.view.connection.SetupState
import com.smartqasa.view.connection.Step
import com.smartqasa.view.connection.phoneDeviceName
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
import kotlin.test.assertNull

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37])
class PhoneDeviceNameTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val site = checkNotNull(Dashboard.forSetup("https://home.example.org"))
    private val MainActivity.draft get() = ViewModelProvider(this)[SetupState::class.java]
    private val MainActivity.field get() = findViewById<EditText>(R.id.name)
    private fun name(value: String) = Settings.Global.putString(app.contentResolver, Settings.Global.DEVICE_NAME, value)

    @Test @Config(sdk = [31, 37])
    fun newRegistrationAndRegisterDeviceUseOneEditableSuggestionPerDraft() {
        if (Build.VERSION.SDK_INT < 33)
            shadowOf(app).grantPermissions(app.packageName + ".DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
        shadowOf(app.getSystemService(ConnectivityManager::class.java)).setActiveNetworkInfo(null)
        name("  Family Phone  ")
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val host = controller.get()
            host.draft.site = site
            host.draft.go(Step.NAME)
            assertEquals(if (Product.kiosk) Build.MODEL.orEmpty().take(60) else "Family Phone", host.field.text.toString())
            host.field.setText("Edited")
            name("Second name")
            host.draft.fail(Problem.REGISTRATION, Step.NAME)
            host.findViewById<View>(R.id.retry).performClick()
            assertEquals("Edited", host.field.text.toString())
            host.field.setText("")
            host.draft.fromManual = true
            host.onBackPressedDispatcher.onBackPressed()
            assertEquals(Step.MANUAL, host.draft.step)
            host.draft.go(Step.NAME)
            assertEquals("", host.field.text.toString())
            val restored = controller.recreate().get()
            assertEquals("", restored.field.text.toString())
            restored.draft.pair(Configuration(site, DisplayMode(Product.kiosk), "sealed"))
            if (!Product.kiosk) assertEquals("Second name", restored.field.text.toString())
            assertNull(shadowOf(restored).lastRequestedPermission)
            assertNull(SettingsStore(app).read())
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test fun deniedMissingOrInvalidNameUsesTheModelAndNeverSplitsASurrogatePair() {
        assertEquals("Model", phoneDeviceName("Model") { throw SecurityException() })
        assertEquals("Model", phoneDeviceName("Model") { throw IllegalStateException() })
        assertEquals("Model", phoneDeviceName("Model") { null })
        assertEquals("Model", phoneDeviceName("Model") { "  \t\n" })
        assertEquals("Front Phone", phoneDeviceName("Model") { "  Front\r\nPhone  " })
        assertEquals("a".repeat(59), phoneDeviceName("Model") { "a".repeat(59) + "📱" })
        assertEquals("a".repeat(58) + "📱", phoneDeviceName("Model") { "a".repeat(58) + "📱!" })
    }
}
