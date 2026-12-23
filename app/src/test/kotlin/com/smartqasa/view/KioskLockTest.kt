package com.smartqasa.view

import android.app.ActivityManager
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.provider.Settings
import com.smartqasa.view.kiosk.KioskLock
import com.smartqasa.view.kiosk.TabletPolicy
import com.smartqasa.view.kiosk.Protection
import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.core.DisplayMode
import android.view.View
import android.view.ViewGroup
import android.graphics.Bitmap
import android.graphics.Canvas
import java.io.File
import java.util.concurrent.TimeUnit
import android.os.Looper
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.util.ReflectionHelpers
import org.robolectric.annotation.GraphicsMode
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37])
class KioskLockTest {
    private val prefs get() = RuntimeEnvironment.getApplication().getSharedPreferences("tablet", 0)
    private var pin = true
    private val previous = setOf("unrelated.app", "installer.app")
    private val view = "com.smartqasa.view"
    private val policy = object : TabletPolicy {
        override var owner = true
        override var unlocked = true
        override var packages = previous
        override var features = 15
        override val allowed get() = view in packages
        var starts = 0
        var stops = 0
        var failed = false
        var state = ActivityManager.LOCK_TASK_MODE_NONE
        var remaining = 0
        var target = 0
        override val mode: Int get() {
            if (remaining > 0 && --remaining == 0) state = target
            return state
        }
        override fun start() {
            starts++
            check(prefs.getBoolean("managed", false))
            check(packages == setOf(view))
            check(features == DevicePolicyManager.LOCK_TASK_FEATURE_BLOCK_ACTIVITY_START_IN_TASK)
            check(!failed)
            target = ActivityManager.LOCK_TASK_MODE_LOCKED
            remaining = 4
        }
        override fun stop() {
            stops++
            check(prefs.getBoolean("managed", false))
            target = ActivityManager.LOCK_TASK_MODE_NONE
            remaining = 4
        }
    }
    private fun session() = KioskLock(prefs, policy, view) { pin }

    @Test fun permissionPromptKeepsTheDrawerAndOnlyAppInfoTemporarilyReleasesProtection() {
        org.junit.Assume.assumeTrue(Product.kiosk)
        val app = RuntimeEnvironment.getApplication()
        val home = checkNotNull(Dashboard.forSetup("https://demo.example.org/"))
        SettingsStore(app).save(Configuration(home, DisplayMode(kiosk = true)))
        val manager = shadowOf(app.packageManager)
        manager.setSystemFeature(PackageManager.FEATURE_MICROPHONE, true)
        if (Product.managed) {
            val admin = ComponentName(app, "com.smartqasa.view.mobile.ViewAdmin")
            shadowOf(app.getSystemService(DevicePolicyManager::class.java)).apply {
                setActiveAdmin(admin)
                setDeviceOwner(admin)
            }
            val target = ComponentName("example.permissioncontroller", "example.permissioncontroller.Grant")
            val info = manager.addActivityIfNotPresent(target)
            info.enabled = true
            info.exported = true
            info.applicationInfo.enabled = true
            info.applicationInfo.flags = info.applicationInfo.flags or ApplicationInfo.FLAG_SYSTEM
            manager.addOrUpdateActivity(info)
            manager.addIntentFilterForActivity(target, IntentFilter("android.content.pm.action.REQUEST_PERMISSIONS").apply {
                addCategory(Intent.CATEGORY_DEFAULT)
            })
        }
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val host = controller.get()
        val holder = ReflectionHelpers.getField<Protection>(host, "protection")
        val lock = session()
        ReflectionHelpers.setField(holder, "lock", lock)
        val loop = shadowOf(Looper.getMainLooper())
        try {
            host.unlockSettings()
            if (Product.managed) assertTrue(runBlocking { lock.set(true) })
            chooseSetting(R.id.permissionReview)
            val drawer = settingsPage()
            chooseSetting(R.id.permissionMicrophone)
            val prompt = checkNotNull(shadowOf(host).lastRequestedPermission)
            assertEquals(listOf(android.Manifest.permission.RECORD_AUDIO), prompt.requestedPermissions.toList())
            controller.pause()
            assertTrue(drawer.isShowing)
            host.onRequestPermissionsResult(prompt.requestCode, prompt.requestedPermissions,
                intArrayOf(PackageManager.PERMISSION_DENIED))
            controller.resume()
            loop.idle()
            assertTrue(drawer.isShowing)
            assertEquals(0, policy.stops)
            assertFalse(holder.pin.showing)

            val target = ComponentName("com.android.settings", "com.android.settings.AppDetails")
            val info = manager.addActivityIfNotPresent(target)
            info.exported = true
            info.enabled = true
            info.applicationInfo.enabled = true
            info.applicationInfo.flags = info.applicationInfo.flags or ApplicationInfo.FLAG_SYSTEM
            manager.addOrUpdateActivity(info)
            manager.addIntentFilterForActivity(target, IntentFilter(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                addCategory(Intent.CATEGORY_DEFAULT)
                addDataScheme("package")
            })
            chooseSetting(R.id.permissionAppSettings)
            loop.idleFor(500, TimeUnit.MILLISECONDS)
            val opened = checkNotNull(shadowOf(host).nextStartedActivity)
            assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, opened.action)
            assertEquals(target, opened.component)
            assertEquals("package:" + host.packageName, opened.dataString)
            assertEquals(Product.managed, lock.managed)
            assertFalse(lock.locked || drawer.isShowing || holder.pin.showing)
            controller.pause().stop().restart().start().resume()
            loop.idleFor(500, TimeUnit.MILLISECONDS)
            assertEquals(Product.managed, lock.active)
            assertEquals(if (Product.managed) 1 else 0, policy.stops)
            host.controls()
            assertTrue(holder.pin.showing)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test @Config(qualifiers = "w1280dp-h800dp-land-night-mdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun protectionConfirmsBothDirectionsWithinOneUnlockedSession() {
        val home = checkNotNull(Dashboard.forSetup("https://demo.example.org/"))
        val app = RuntimeEnvironment.getApplication()
        if (Product.managed) shadowOf(app.getSystemService(DevicePolicyManager::class.java)).apply {
            val admin = android.content.ComponentName(app, "com.smartqasa.view.mobile.ViewAdmin")
            setActiveAdmin(admin)
            setDeviceOwner(admin)
        }
        SettingsStore(app).save(Configuration(home, DisplayMode(kiosk = true)))
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        val holder = ReflectionHelpers.getField<Protection>(activity, "protection")
        val lock = session()
        ReflectionHelpers.setField(holder, "lock", lock)
        activity.unlockSettings()
        chooseSetting(R.id.openSettings, R.id.kioskMode)
        val page = settingsPage()
        val root = checkNotNull(page.findViewById<ViewGroup>(R.id.device_settings_page))
        fun save(label: String) {
            page.refresh()
            shadowOf(Looper.getMainLooper()).idleFor(400, TimeUnit.MILLISECONDS)
            root.measure(View.MeasureSpec.makeMeasureSpec(1280, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
            root.layout(0, 0, 1280, 800)
            val image = Bitmap.createBitmap(1280, 800, Bitmap.Config.ARGB_8888)
            root.draw(Canvas(image))
            val output = File("build/reports/previews/${BuildConfig.FLAVOR}-protection-$label.png")
            output.parentFile.mkdirs()
            output.outputStream().use { check(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        }
        fun confirm(accept: Boolean = true) {
            checkNotNull(page.findViewById<View>(R.id.kioskProtection)).performClick()
            val dialog = org.robolectric.shadows.ShadowDialog.getLatestDialog() as androidx.appcompat.app.AlertDialog
            assertTrue(dialog.isShowing)
            if (accept) dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).performClick()
            else dialog.cancel()
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse(holder.pin.showing)
        }
        save("off")
        confirm(false)
        assertEquals(0, policy.starts)
        confirm()
        shadowOf(Looper.getMainLooper()).idleFor(950, TimeUnit.MILLISECONDS)
        assertTrue(lock.active)
        save("on")
        confirm(false)
        assertTrue(lock.active)
        confirm()
        shadowOf(Looper.getMainLooper()).idleFor(550, TimeUnit.MILLISECONDS)
        assertFalse(lock.locked)
        assertFalse(lock.managed)
        assertTrue(holder.pin.verifier.enabled)
        page.dismiss()
        activity.controls()
        assertTrue(holder.pin.showing)
        holder.pin.dismiss()
        controller.pause().stop().destroy()
    }

    @Test fun drawerExitPausesAnOwnedSessionAndNextLaunchRestoresIt() = runBlocking {
        val lock = session()
        assertTrue(lock.set(true))
        assertTrue(lock.pauseForExit())
        assertFalse(lock.locked)
        assertTrue(lock.managed)
        assertEquals(1, policy.stops)
        val next = session()
        assertTrue(next.resume())
        assertTrue(next.active)
        assertTrue(next.set(false))
        assertEquals(previous, policy.packages)
        assertEquals(15, policy.features)
    }

    @Test fun drawerExitLeavesExternalLocksAndPinningAlone() = runBlocking {
        val lock = session()
        policy.state = ActivityManager.LOCK_TASK_MODE_PINNED
        assertFalse(lock.pauseForExit())
        policy.state = ActivityManager.LOCK_TASK_MODE_LOCKED
        assertFalse(lock.pauseForExit())
        assertEquals(0, policy.stops)
    }

    @Test fun asynchronousStartAndExitRestoreAppsAndFeaturesAcrossRelaunch() = runBlocking {
        val lock = session()
        assertTrue(lock.set(true))
        assertTrue(lock.active)
        assertTrue(lock.set(true))
        assertTrue(session().resume())
        assertEquals(1, policy.starts)
        policy.state = ActivityManager.LOCK_TASK_MODE_NONE
        assertTrue(session().resume())
        assertEquals(2, policy.starts)
        assertTrue(session().set(false))
        assertTrue(session().set(false))
        assertEquals(1, policy.stops)
        assertFalse(lock.managed)
        assertFalse(lock.active)
        assertEquals(previous, policy.packages)
        assertEquals(15, policy.features)
        assertFalse(session().resume())
        assertTrue(pin)
    }

    @Test fun pinAloneOrExternalOrPinnedSessionsNeverGiveControl() = runBlocking {
        assertFalse(session().resume())
        pin = false
        assertFalse(session().set(true))
        pin = true
        policy.owner = false
        assertFalse(session().set(true))
        policy.owner = true
        policy.unlocked = false
        assertFalse(session().set(true))
        policy.unlocked = true
        for (mode in listOf(ActivityManager.LOCK_TASK_MODE_PINNED, ActivityManager.LOCK_TASK_MODE_LOCKED)) {
            policy.state = mode
            assertFalse(session().available)
            assertFalse(session().set(false))
            assertFalse(session().set(true))
        }
        assertEquals(0, policy.starts + policy.stops)
        assertEquals(previous, policy.packages)
        assertEquals(15, policy.features)
    }

    @Test fun anOlderPermittedSessionHasOnlyALocalReleaseOnAnUnmanagedUpgrade() = runBlocking {
        prefs.edit().putBoolean("managed", true).commit()
        policy.owner = false
        policy.state = ActivityManager.LOCK_TASK_MODE_LOCKED
        policy.packages = previous + view
        assertTrue(session().legacyExit)
        assertFalse(session().active)
        assertFalse(session().remoteReady)
        assertFalse(session().resume())
        assertFalse(session().set(true))
        pin = false
        assertFalse(session().set(false))
        pin = true
        assertTrue(session().set(false))
        assertFalse(session().legacyExit)
        assertEquals(0, policy.starts)
        assertEquals(1, policy.stops)
        assertEquals(previous + view, policy.packages)
        assertEquals(15, policy.features)
        // A different task with no local ownership record can never be released.
        policy.state = ActivityManager.LOCK_TASK_MODE_LOCKED
        assertFalse(session().set(false))
        assertEquals(1, policy.stops)
    }

    @Test fun failureRestoresPriorPolicyAndNeverReportsProtection() = runBlocking {
        policy.failed = true
        val lock = session()
        assertFalse(lock.set(true))
        assertFalse(lock.active)
        assertFalse(lock.managed)
        assertEquals(previous, policy.packages)
        assertEquals(15, policy.features)
    }

    @Test fun upgradeHardensExistingViewSessionAndDoesNotClaimExternalLock() = runBlocking {
        policy.state = ActivityManager.LOCK_TASK_MODE_LOCKED
        prefs.edit().putBoolean("managed", false).commit()
        assertFalse(session().resume())
        assertFalse(session().set(false))
        assertEquals(15, policy.features)
        prefs.edit().putBoolean("managed", true).commit()
        assertTrue(session().resume())
        assertTrue(session().active)
        assertEquals(0, policy.starts)
        assertEquals(setOf(view), policy.packages)
        policy.packages = setOf(view, "new.admin.choice")
        assertFalse(session().active)
        assertFalse(session().resume())
        assertTrue(session().set(false))
        assertEquals(setOf(view, "new.admin.choice"), policy.packages)
        assertEquals(15, policy.features)
    }
}
