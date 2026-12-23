package com.smartqasa.view

import android.content.DialogInterface
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import androidx.appcompat.app.AlertDialog
import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.core.DisplayMode
import com.smartqasa.view.kiosk.SETTINGS_TIMEOUT_MS
import com.smartqasa.view.kiosk.confirm
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37])
class KioskDrawerSessionTest {
    private val loop get() = shadowOf(Looper.getMainLooper())

    private fun screen(kiosk: Boolean = true) = run {
        val site = checkNotNull(Dashboard.forSetup("https://home.example.org/dashboard"))
        SettingsStore(RuntimeEnvironment.getApplication()).save(Configuration(site, DisplayMode(kiosk)))
        Robolectric.buildActivity(MainActivity::class.java).setup()
    }

    @Test fun nestedConfirmationSharesTheIdleTimerAndCannotBeUsedAfterTimeout() {
        val controller = screen()
        val host = controller.get()
        host.unlockSettings()
        val page = settingsPage()
        var accepted = false
        host.confirm(R.string.turn_protection_off, R.string.protection_stop_info, R.string.disable_option) {
            accepted = true
        }
        page.onWindowFocusChanged(false)
        val prompt = ShadowDialog.getLatestDialog() as AlertDialog
        val button = prompt.getButton(DialogInterface.BUTTON_POSITIVE)
        loop.idleFor(SETTINGS_TIMEOUT_MS - 1_000, TimeUnit.MILLISECONDS)
        assertTrue(prompt.isShowing && page.isShowing)
        checkNotNull(prompt.window?.callback).dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN))
        loop.idleFor(SETTINGS_TIMEOUT_MS - 1_000, TimeUnit.MILLISECONDS)
        assertTrue(prompt.isShowing && page.isShowing)
        loop.idleFor(1_000, TimeUnit.MILLISECONDS)
        assertFalse(prompt.isShowing || page.isShowing)
        host.controls()
        assertNotNull(ShadowDialog.getLatestDialog().findViewById<View>(R.id.kiosk_pin))
        submitPin()
        assertTrue(settingsPage().isShowing)
        button.performClick()
        loop.idle()
        assertFalse(accepted)
        controller.pause().stop().destroy()
    }

    @Test fun pauseAloneClosesDrawerAndPinEditorAndRequiresFreshUnlock() {
        val controller = screen()
        val host = controller.get()
        host.unlockSettings()
        val page = settingsPage()
        chooseSetting(R.id.openSettings, R.id.kioskMode, R.id.pinSettings)
        val editor = ShadowDialog.getLatestDialog()
        assertTrue(editor.isShowing)
        controller.pause()
        assertFalse(page.isShowing || editor.isShowing)
        controller.resume()
        host.controls()
        assertNotNull(ShadowDialog.getLatestDialog().findViewById<View>(R.id.kiosk_pin))
        controller.pause().stop().destroy()
    }

    @Test fun nonKioskDrawerKeepsItsOwnPauseAndInactivityBehavior() {
        val controller = screen(kiosk = false)
        controller.get().controls()
        val page = settingsPage()
        controller.pause().resume()
        loop.idleFor(SETTINGS_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        assertTrue(page.isShowing)
        page.dismiss()
        controller.pause().stop().destroy()
    }
}
