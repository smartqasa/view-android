package com.smartqasa.view

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.DialogInterface
import android.net.ConnectivityManager
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.core.DisplayMode
import com.smartqasa.view.kiosk.Verifier
import com.smartqasa.view.mobile.ViewAdmin
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37], qualifiers = "w411dp-h915dp-xhdpi")
class SettingsAccessTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val store get() = SettingsStore(app)
    private val site = checkNotNull(Dashboard.forSetup("https://example.org/dash"))
    private fun screen(kiosk: Boolean, owner: Boolean = false): MainActivity {
        shadowOf(app.getSystemService(ConnectivityManager::class.java)).setActiveNetworkInfo(null)
        if (owner) {
            val admin = ComponentName(app, ViewAdmin::class.java)
            shadowOf(app.getSystemService(DevicePolicyManager::class.java)).apply {
                setActiveAdmin(admin)
                setDeviceOwner(admin)
            }
        }
        store.save(Configuration(site, DisplayMode(kiosk), "sealed", webhook = "fixture"))
        return Robolectric.buildActivity(MainActivity::class.java).setup().get()
    }

    private fun MainActivity.swipe(start: Float = 818f, dx: Float = 260f, dy: Float = 0f,
        finish: Int = MotionEvent.ACTION_UP) {
        val view = findViewById<View>(R.id.swipeDashboard)
        view.layout(0, 0, 822, 1830)
        fun touch(action: Int, fraction: Float) {
            val event = MotionEvent.obtain(100, 100 + (fraction * 250).toLong(), action,
                start - dx * fraction, 915 + dy * fraction, 0)
            view.dispatchTouchEvent(event)
            event.recycle()
        }
        touch(MotionEvent.ACTION_DOWN, 0f)
        touch(MotionEvent.ACTION_MOVE, 0.5f)
        touch(finish, 1f)
    }

    @Test fun onlyDeliberateInwardSwipesOpenSettingsWithoutChangingPhoneOrHistory() {
        val phone = screen(false)
        phone.swipe(start = 550f)
        phone.swipe(start = 1f, dx = -300f)
        phone.swipe(dx = 36f)
        phone.swipe(dy = 410f)
        phone.swipe(finish = MotionEvent.ACTION_CANCEL)
        phone.swipe(finish = MotionEvent.ACTION_POINTER_DOWN)
        assertNull(ShadowDialog.getLatestDialog())
        phone.swipe()
        val page = settingsPage()
        assertNotNull(page.findViewById<View>(R.id.dashboardSettings))
        assertNull(page.findViewById<View>(R.id.viewUpdates))
        assertNull(page.findViewById<View>(R.id.powerSettings))
        assertEquals(-1, page.window!!.attributes.width)
        assertEquals(-1, page.window!!.attributes.height)
        chooseSetting(R.id.deviceControls, R.id.settings_back, R.id.settings_back)
        assertFalse(page.isShowing)
        assertEquals(false, store.read()?.display?.kiosk)
        assertEquals(site.url, store.read()?.dashboard?.url)
    }

    @Test fun protectedKioskRequiresPinForSwipeBackAndOfflineOptions() {
        Verifier(app.getSharedPreferences("control_pin", 0)) { code, _ -> code }.set("1234", "0000000000000000")
        val kiosk = screen(true)
        fun cancel() {
            val dialog = ShadowDialog.getLatestDialog() as AlertDialog
            assertTrue(dialog.isShowing)
            assertTrue(dialog.window!!.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
            assertNull(dialog.findViewById<View>(R.id.device_settings_page))
            assertEquals(kiosk.getString(R.string.pin_ask), dialog.findViewById<TextView>(android.R.id.message)!!.text)
            dialog.cancel()
            shadowOf(Looper.getMainLooper()).idle()
        }
        kiosk.swipe()
        cancel()
        kiosk.onBackPressedDispatcher.onBackPressed()
        cancel()
        kiosk.findViewById<View>(R.id.options).performClick()
        cancel()
        assertEquals(true, store.read()?.display?.kiosk)
    }

    @Test fun managedKioskHasItsOwnUpdatePageAndRequiresSeparateConsent() {
        val kiosk = screen(true, owner = true)
        kiosk.swipe()
        val page = settingsPage()
        assertNull(page.findViewById<View>(R.id.dashboardSettings))
        chooseSetting(R.id.viewUpdates)
        assertTrue(page.findViewById<TextView>(R.id.updateStatus)!!.text.contains(BuildConfig.VERSION_NAME))
        assertNotNull(page.findViewById<View>(R.id.checkUpdate))
        assertNotNull(page.findViewById<View>(R.id.installUpdate))
        assertNotNull(page.findViewById<View>(R.id.releaseChannel))
        chooseSetting(R.id.remoteUpdates)
        val prompt = ShadowDialog.getLatestDialog() as AlertDialog
        assertFalse(checkNotNull(store.read()).remoteUpdates)
        prompt.getButton(DialogInterface.BUTTON_POSITIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        val saved = checkNotNull(store.read())
        assertTrue(saved.remoteUpdates)
        assertFalse(saved.commands || saved.overnight)
        page.findViewById<View>(R.id.remoteUpdates)!!.performClick()
        assertFalse(checkNotNull(store.read()).remoteUpdates)
        page.onWindowFocusChanged(true)
        shadowOf(Looper.getMainLooper()).idleFor(61, TimeUnit.SECONDS)
        assertFalse(page.isShowing)
    }
}
