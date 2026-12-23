package com.smartqasa.view

import android.app.KeyguardManager
import android.content.Intent
import android.os.Looper
import android.view.View
import android.view.WindowManager
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowBiometricPrompt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37])
class AppLockTest {
    private val app get() = RuntimeEnvironment.getApplication()

    @Test fun gracePeriodUsesElapsedTimeAndScreenOffAlwaysRelocks() {
        assertTrue(AppLock.expired(100, 100, 0, false))
        for (delay in listOf(1, 5, 15)) {
            val end = 100 + delay * 60_000L
            assertFalse(AppLock.expired(100, end - 1, delay, false))
            assertTrue(AppLock.expired(100, end, delay, false))
            assertTrue(AppLock.expired(100, 101, delay, true))
            assertTrue(AppLock.expired(100, 99, delay, false))
        }
        assertTrue(AppLock.expired(100, 101, 30, false))
    }

    @Test fun unlockIsSingleUseShortLivedAndNeverRestoredInAnotherTask() {
        val ticket = UnlockHandoff()
        assertFalse(ticket.consume(100))
        ticket.issue(100)
        assertFalse(UnlockHandoff().consume(101))
        assertTrue(ticket.consume(101))
        assertFalse(ticket.consume(101))
        ticket.issue(200)
        assertFalse(ticket.consume(5201))
        ticket.issue(300)
        ticket.clear()
        assertFalse(ticket.consume(300))
    }

    @Test fun launchAndNewShortcutWaitBehindSecureScreenEvenWithoutEnrolledCredentials() {
        app.getSharedPreferences("app_lock", 0).edit().putBoolean("enabled", true).apply()
        shadowOf(app.getSystemService(KeyguardManager::class.java)).setIsDeviceSecure(false)
        val intent = Intent(Intent.ACTION_ASSIST).putExtra("unlocked", true)
        val controller = Robolectric.buildActivity(MainActivity::class.java, intent).setup()
        val host = controller.get()
        try {
            assertTrue(host.appLock.enabled)
            assertEquals(0, host.appLock.minutes)
            assertTrue(host.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
            assertNull(host.findViewById<View>(R.id.dashboardRoot))
            host.onUserInteraction()
            assertNotNull(host.findViewById<View>(R.id.unlockView)).performClick()
            controller.newIntent(Intent(Intent.ACTION_APPLICATION_PREFERENCES))
            assertNotNull(host.findViewById<View>(R.id.unlockView))
            assertNull(host.findViewById<View>(R.id.dashboardRoot))
            assertEquals(Intent.ACTION_APPLICATION_PREFERENCES, host.appLock.takeShortcut()?.action)
            assertNull(host.appLock.takeShortcut())
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test fun defaultIsOffAndCannotBeEnabledWithoutAnAndroidScreenLock() {
        shadowOf(app.getSystemService(KeyguardManager::class.java)).setIsDeviceSecure(false)
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val host = controller.get()
        try {
            assertFalse(host.appLock.enabled)
            assertNull(host.findViewById<View>(R.id.unlockView))
            host.appLock.change(true, 1) { error("must require credentials") }
            assertFalse(host.appLock.enabled)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test fun changingTheLockRequiresAFreshSuccessfulSystemPrompt() {
        shadowOf(app.getSystemService(KeyguardManager::class.java)).setIsDeviceSecure(true)
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val host = controller.get()
        val main = shadowOf(Looper.getMainLooper())
        try {
            var changes = 0
            host.appLock.change(true, 5) { changes++ }
            assertNotNull(ShadowBiometricPrompt.getCurrentPrompt())
            ShadowBiometricPrompt.failCurrentSessionOnce()
            main.idle()
            assertFalse(host.appLock.enabled)
            ShadowBiometricPrompt.authenticateCurrentSessionSuccessfully()
            main.idle()
            assertTrue(host.appLock.enabled)
            assertEquals(5, host.appLock.minutes)
            assertTrue(host.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
            host.appLock.change(false, 0) { changes++ }
            ShadowBiometricPrompt.cancelCurrentSession()
            main.idle()
            assertTrue(host.appLock.enabled)
            assertEquals(1, changes)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test fun canceledUnlockStaysLockedAndOnlySuccessOpensView() {
        app.getSharedPreferences("app_lock", 0).edit().putBoolean("enabled", true).apply()
        shadowOf(app.getSystemService(KeyguardManager::class.java)).setIsDeviceSecure(true)
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val main = shadowOf(Looper.getMainLooper())
        try {
            main.idle()
            assertNotNull(ShadowBiometricPrompt.getCurrentPrompt())
            ShadowBiometricPrompt.cancelCurrentSession()
            main.idle()
            assertNull(controller.get().findViewById<View>(R.id.dashboardRoot))
            assertNotNull(controller.get().findViewById<View>(R.id.unlockView)).performClick()
            ShadowBiometricPrompt.authenticateCurrentSessionSuccessfully()
            main.idle()
            assertNull(controller.get().findViewById<View>(R.id.unlockView))
            assertTrue(controller.get().window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
            controller.recreate()
            main.idle()
            assertNotNull(controller.get().findViewById<View>(R.id.unlockView))
        } finally {
            controller.pause().stop().destroy()
        }
    }
}
