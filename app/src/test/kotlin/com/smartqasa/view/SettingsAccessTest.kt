package com.smartqasa.view

import android.app.ActivityManager
import android.app.KeyguardManager
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.DialogInterface
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.os.Build
import android.os.Looper
import android.provider.Settings
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.text.method.PasswordTransformationMethod
import android.widget.EditText
import android.widget.SeekBar
import android.widget.TextView
import androidx.activity.BackEventCompat
import androidx.appcompat.app.AlertDialog
import androidx.core.view.children
import com.google.android.material.textfield.TextInputLayout
import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.core.DisplayMode
import com.smartqasa.view.kiosk.AppReturn
import com.smartqasa.view.kiosk.Controls
import com.smartqasa.view.kiosk.Verifier
import org.junit.Assume.assumeTrue
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowToast
import org.robolectric.util.ReflectionHelpers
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
    private val site = checkNotNull(Dashboard.forSetup("https://example.org/portal"))
    private fun screen(kiosk: Boolean, owner: Boolean = false): MainActivity {
        if (android.os.Build.VERSION.SDK_INT < 33)
            shadowOf(app).grantPermissions(app.packageName + ".DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
        shadowOf(app.getSystemService(ConnectivityManager::class.java)).setActiveNetworkInfo(null)
        if (owner) {
            val admin = ComponentName(app, "com.smartqasa.view.mobile.ViewAdmin")
            shadowOf(app.getSystemService(DevicePolicyManager::class.java)).apply {
                setActiveAdmin(admin)
                setDeviceOwner(admin)
            }
        }
        store.save(Configuration(site, DisplayMode(kiosk), "sealed", installId = "fixture"))
        return Robolectric.buildActivity(MainActivity::class.java).setup().get()
    }

    private fun MainActivity.swipe(start: Float = 818f, dx: Float = 260f, dy: Float = 0f,
        finish: Int = MotionEvent.ACTION_UP) {
        val view = findViewById<View>(R.id.dashboardRoot)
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

    @Test fun drawerActionsMatchTheProductAndBackRestoresEachLevel() {
        val host = screen(Product.kiosk, owner = Product.managed)
        if (Product.kiosk) host.unlockSettings() else host.openPhoneDrawer()
        val page = settingsPage()
        fun checkDrawer() {
            val list = assertNotNull(page.findViewById<View>(R.id.openSettings)).parent as ViewGroup
            val actions = list.children.filter { it.isClickable }.toList()
            val expected = if (Product.kiosk) listOf(R.id.openSettings to "Settings", R.id.permissionReview to "Permissions", R.id.reload to "Reload Dashboard",
                R.id.playStore to "Play Store", R.id.androidSettings to "Android settings", R.id.exitView to "Exit")
            else listOf(R.id.openSettings to "Settings", R.id.reload to "Reload dashboard", R.id.exitView to "Exit View")
            assertEquals(expected, actions.map { it.id to it.contentDescription.toString().substringBefore(',') })
            assertNotNull(page.findViewById<View>(R.id.device_ip))
            assertTrue(list.children.filterIsInstance<TextView>().any { it.text.endsWith(BuildConfig.VERSION_NAME) })
            assertNull(page.findViewById<View>(R.id.returnHome))
        }
        checkDrawer()
        chooseSetting(R.id.openSettings)
        assertNull(page.findViewById<View>(R.id.device_ip))
        assertNull(page.findViewById<View>(R.id.reload))
        assertNull(page.findViewById<View>(R.id.playStore))
        if (Product.kiosk) assertNull(page.findViewById<View>(R.id.androidSettings))
        else assertNotNull(page.findViewById<View>(R.id.androidSettings))
        val home = assertNotNull(page.findViewById<ViewGroup>(R.id.returnHome))
        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_YES, home.importantForAccessibility)
        assertTrue(home.children.all { it.importantForAccessibility == View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS })
        assertFalse(home.contentDescription.contains("Go back to the saved dashboard"))
        assertEquals(Product.kiosk, page.findViewById<View>(R.id.kioskMode) != null)
        assertEquals(Product.managed, page.findViewById<View>(R.id.tabletApps) != null)
        chooseSetting(R.id.sharingSettings)
        assertNotNull(page.findViewById<View>(R.id.reports))
        assertNotNull(page.findViewById<View>(R.id.locationSettings))
        page.onBackPressedDispatcher.onBackPressed()
        assertNotNull(page.findViewById<View>(R.id.sharingSettings))
        assertNull(page.findViewById<View>(R.id.locationSettings))
        page.onBackPressedDispatcher.onBackPressed()
        checkDrawer()
        page.onBackPressedDispatcher.onBackPressed()
        settleDrawer()
        assertFalse(page.isShowing)
    }

    @Test @Config(sdk = [29, 37])
    fun playStoreIsResolvedAtTapAndOpensOnlyFromTheUnlockedTabletDrawer() {
        val host = screen(Product.kiosk, owner = Product.managed)
        if (!Product.kiosk) {
            host.openPhoneDrawer()
            assertNull(settingsPage().findViewById<View>(R.id.playStore))
            return
        }
        host.testPin()
        host.swipe()
        assertNull(prompt().findViewById<View>(R.id.playStore))
        assertNull(prompt().findViewById<View>(R.id.androidSettings))
        submitPin()
        val drawer = settingsPage()
        chooseSetting(R.id.playStore)
        assertEquals(host.getString(R.string.play_store_unavailable), ShadowToast.getTextOfLatestToast())
        assertTrue(drawer.isShowing)
        assertNull(shadowOf(host).nextStartedActivity)

        val target = installPlayStore(host)
        chooseSetting(R.id.playStore)
        val launch = assertNotNull(shadowOf(host).nextStartedActivity)
        assertEquals(Intent.ACTION_MAIN, launch.action)
        assertTrue(launch.hasCategory(Intent.CATEGORY_LAUNCHER))
        assertEquals(target, launch.component)
        assertNull(launch.data)
        assertNull(launch.extras)
        assertNull(shadowOf(host).nextStartedActivity)
        settleDrawer()
        assertFalse(drawer.isShowing)
    }

    private fun installPlayStore(host: MainActivity): ComponentName {
        val target = ComponentName("com.android.vending", "com.android.vending.Store")
        val packages = shadowOf(host.packageManager)
        val info = packages.addActivityIfNotPresent(target)
        info.enabled = true
        info.exported = true
        info.applicationInfo.enabled = true
        packages.addOrUpdateActivity(info)
        packages.addIntentFilterForActivity(target, IntentFilter(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
        })
        return target
    }

    @Test fun managedMicrophonePromptAllowsOnlyTheSystemHandlerUntilTheResult() {
        assumeTrue(Product.managed)
        val host = screen(true, owner = true)
        val hardware = shadowOf(host.packageManager)
        hardware.setSystemFeature(PackageManager.FEATURE_MICROPHONE, true)
        host.unlockSettings()
        val policy = host.getSystemService(DevicePolicyManager::class.java)
        val admin = ComponentName(host, "com.smartqasa.view.mobile.ViewAdmin")
        val tasks = host.getSystemService(ActivityManager::class.java)
        val flags = DevicePolicyManager.LOCK_TASK_FEATURE_BLOCK_ACTIVITY_START_IN_TASK
        policy.setLockTaskFeatures(admin, flags)
        policy.setLockTaskPackages(admin, arrayOf(host.packageName))
        val journal = host.getSharedPreferences("tablet", 0)
        journal.edit().putBoolean("managed", true).putInt("lockFeatures", 0).apply()
        shadowOf(tasks).setLockTaskModeState(ActivityManager.LOCK_TASK_MODE_LOCKED)
        val target = ComponentName("example.permissioncontroller", "example.permissioncontroller.Grant")
        val info = hardware.addActivityIfNotPresent(target)
        info.exported = true
        info.enabled = true
        info.applicationInfo.enabled = true
        hardware.addOrUpdateActivity(info)
        hardware.addIntentFilterForActivity(target, IntentFilter("android.content.pm.action.REQUEST_PERMISSIONS").apply {
            addCategory(Intent.CATEGORY_DEFAULT)
        })
        chooseSetting(R.id.permissionReview, R.id.permissionMicrophone)
        assertNull(shadowOf(host).lastRequestedPermission)
        assertEquals(listOf(host.packageName), policy.getLockTaskPackages(admin).toList())
        assertFalse(journal.contains("guest"))

        info.applicationInfo.flags = info.applicationInfo.flags or ApplicationInfo.FLAG_SYSTEM
        hardware.addOrUpdateActivity(info)
        chooseSetting(R.id.permissionMicrophone)
        val prompt = assertNotNull(shadowOf(host).lastRequestedPermission)
        assertEquals(listOf(android.Manifest.permission.RECORD_AUDIO), prompt.requestedPermissions.toList())
        assertEquals(setOf(host.packageName, target.packageName), policy.getLockTaskPackages(admin).toSet())
        assertEquals(ActivityManager.LOCK_TASK_MODE_LOCKED, tasks.lockTaskModeState)
        assertEquals(flags, policy.getLockTaskFeatures(admin))
        host.onRequestPermissionsResult(prompt.requestCode, prompt.requestedPermissions,
            intArrayOf(PackageManager.PERMISSION_DENIED))
        assertEquals(ActivityManager.LOCK_TASK_MODE_LOCKED, tasks.lockTaskModeState)
        assertEquals(listOf(host.packageName), policy.getLockTaskPackages(admin).toList())
        assertFalse(journal.contains("guest"))
        assertTrue(settingsPage().isShowing)
    }

    @Test @Config(sdk = [29, 37])
    fun playStoreKeepsManagedProtectionAndLeavesNoPermanentException() {
        assumeTrue(Product.managed)
        val host = screen(true, owner = true)
        val target = installPlayStore(host)
        host.unlockSettings()
        val policy = host.getSystemService(DevicePolicyManager::class.java)
        val admin = ComponentName(host, "com.smartqasa.view.mobile.ViewAdmin")
        val tasks = host.getSystemService(ActivityManager::class.java)
        if (Build.VERSION.SDK_INT >= 30)
            policy.setLockTaskFeatures(admin, DevicePolicyManager.LOCK_TASK_FEATURE_BLOCK_ACTIVITY_START_IN_TASK)
        policy.setLockTaskPackages(admin, arrayOf(host.packageName))
        val tablet = host.getSharedPreferences("tablet", 0)
        tablet.edit().putBoolean("managed", true).putInt("lockFeatures", 0).apply()
        shadowOf(tasks).setLockTaskModeState(ActivityManager.LOCK_TASK_MODE_LOCKED)
        chooseSetting(R.id.playStore)
        if (Build.VERSION.SDK_INT < 30) {
            assertEquals(host.getString(R.string.play_store_protected), ShadowToast.getTextOfLatestToast())
            assertNull(shadowOf(host).nextStartedActivity)
            assertTrue(settingsPage().isShowing)
        } else {
            assertEquals(target, assertNotNull(shadowOf(host).nextStartedActivity).component)
            assertEquals(setOf(host.packageName, target.packageName), policy.getLockTaskPackages(admin).toSet())
            AppReturn.end(host)
        }
        assertEquals(ActivityManager.LOCK_TASK_MODE_LOCKED, tasks.lockTaskModeState)
        assertEquals(listOf(host.packageName), policy.getLockTaskPackages(admin).toList())
        assertFalse(tablet.contains("guest"))
    }

    @Test @Config(sdk = [29, 30, 37])
    fun unlockedTabletOpensAndroidSettingsOfflineWithoutAskingHomeAssistantAndRestoresPolicy() {
        assumeTrue(Product.kiosk)
        val host = screen(true, owner = Product.managed)
        val target = ComponentName("com.android.settings", "com.android.settings.Settings")
        val packages = shadowOf(host.packageManager)
        val info = packages.addActivityIfNotPresent(target)
        info.enabled = true
        info.exported = true
        info.applicationInfo.enabled = true
        info.applicationInfo.flags = info.applicationInfo.flags or ApplicationInfo.FLAG_SYSTEM
        packages.addOrUpdateActivity(info)
        packages.addIntentFilterForActivity(target, IntentFilter(Settings.ACTION_SETTINGS).apply {
            addCategory(Intent.CATEGORY_DEFAULT)
        })
        val controls = ReflectionHelpers.getField<Controls>(host, "device")
        val noQuery: ((Boolean) -> Unit) -> Unit = { error("Tablet must not query Home Assistant for local settings") }
        ReflectionHelpers.setField(controls, "androidSettingsAllowed", noQuery)
        host.unlockSettings()
        val drawer = settingsPage()
        chooseSetting(R.id.openSettings)
        assertNull(drawer.findViewById<View>(R.id.androidSettings))
        drawer.onBackPressedDispatcher.onBackPressed()
        val unprotectedRow = assertNotNull(drawer.findViewById<View>(R.id.androidSettings))
        assertTrue(unprotectedRow.isShown)
        val policy = host.getSystemService(DevicePolicyManager::class.java)
        val admin = ComponentName(host, "com.smartqasa.view.mobile.ViewAdmin")
        val tasks = host.getSystemService(ActivityManager::class.java)
        if (Product.managed) {
            if (Build.VERSION.SDK_INT >= 30)
                policy.setLockTaskFeatures(admin, DevicePolicyManager.LOCK_TASK_FEATURE_BLOCK_ACTIVITY_START_IN_TASK)
            policy.setLockTaskPackages(admin, arrayOf(host.packageName))
            host.getSharedPreferences("tablet", 0).edit().putBoolean("managed", true).putInt("lockFeatures", 0).apply()
            shadowOf(tasks).setLockTaskModeState(ActivityManager.LOCK_TASK_MODE_LOCKED)
            drawer.refresh()
        }
        if (Product.managed && Build.VERSION.SDK_INT < 30) {
            assertNull(drawer.findViewById<View>(R.id.androidSettings))
            assertTrue(assertNotNull(drawer.findViewById<View>(R.id.playStore)).isShown)
            unprotectedRow.performClick()
            assertNull(shadowOf(host).nextStartedActivity)
            assertTrue(drawer.isShowing)
            assertEquals(ActivityManager.LOCK_TASK_MODE_LOCKED, tasks.lockTaskModeState)
            assertEquals(listOf(host.packageName), policy.getLockTaskPackages(admin).toList())
            host.getSharedPreferences("tablet", 0).edit().putBoolean("managed", false).apply()
            shadowOf(tasks).setLockTaskModeState(ActivityManager.LOCK_TASK_MODE_NONE)
            drawer.refresh()
        }
        chooseSetting(R.id.androidSettings)
        val request = assertNotNull(shadowOf(host).nextStartedActivity)
        assertEquals(target, request.component)
        assertEquals(Settings.ACTION_SETTINGS, request.action)
        assertFalse(drawer.isShowing)
        if (Product.managed && Build.VERSION.SDK_INT >= 30) {
            assertEquals(setOf(host.packageName, target.packageName), policy.getLockTaskPackages(admin).toSet())
            controls.apps.resume()
            assertEquals(ActivityManager.LOCK_TASK_MODE_LOCKED, tasks.lockTaskModeState)
            assertEquals(listOf(host.packageName), policy.getLockTaskPackages(admin).toList())
        }
    }

    @Test fun phoneHasPersonalFeaturesAndLocalSettingsWithoutAdministration() {
        val phone = screen(false, owner = true)
        phone.controls()
        chooseSetting(R.id.openSettings)
        val drawer = settingsPage()
        assertNull(drawer.findViewById<View>(R.id.remoteSettings))
        assertNull(drawer.findViewById<View>(R.id.viewUpdates))
        assertNotNull(drawer.findViewById<View>(R.id.deviceControls))
        assertNotNull(drawer.findViewById<View>(R.id.messageSettings))
    }

    @Test @Config(sdk = [31, 37])
    fun onlyLeftwardSwipeFromPhysicalRightEdgeOpensPhoneDrawer() {
        val phone = screen(false)
        phone.swipe(start = 550f)
        phone.swipe(start = 1f, dx = -300f)
        phone.swipe(start = 766f)
        phone.swipe(dx = -220f)
        phone.swipe(dx = 36f)
        phone.swipe(dy = 410f)
        phone.swipe(finish = MotionEvent.ACTION_CANCEL)
        phone.swipe(finish = MotionEvent.ACTION_POINTER_DOWN)
        assertNull(ShadowDialog.getLatestDialog())
        phone.swipe()
        val page = settingsPage()
        chooseSetting(R.id.openSettings)
        assertNotNull(page.findViewById<View>(R.id.dashboardSettings))
        assertNull(page.findViewById<View>(R.id.viewUpdates))
        assertEquals(-1, page.window!!.attributes.width)
        assertEquals(-1, page.window!!.attributes.height)
        chooseSetting(R.id.deviceControls)
        val sound = prompt()
        assertNotNull(sound.findViewById<View>(R.id.channels))
        assertNull(page.findViewById<View>(R.id.volumeAdjustments))
        assertNull(page.findViewById<View>(R.id.brightnessSetting))
        assertNull(page.findViewById<View>(R.id.keepAwake))
        sound.dismiss()
        assertNotNull(page.findViewById<View>(R.id.dashboardSettings))
        page.findViewById<View>(R.id.settings_back)!!.performClick()
        page.findViewById<View>(R.id.settings_close)!!.performClick()
        settleDrawer()
        assertFalse(page.isShowing)
        assertEquals(false, store.read()?.display?.kiosk)
        assertEquals(site.url, store.read()?.dashboard?.url)
    }

    @Test @Config(sdk = [31, 37])
    fun portalAreaHandleKeepsLeftEdgeDragWithoutViewInterception() {
        val host = screen(Product.kiosk)
        val root = host.findViewById<SettingsSwipeLayout>(R.id.dashboardRoot)
        root.layout(0, 0, 822, 1830)
        assertFalse(root.systemGestureExclusionRects.any { it.contains(1, 915) })
        root.portal = true
        assertTrue(root.systemGestureExclusionRects.any { it.contains(1, 915) })
        assertTrue(root.systemGestureExclusionRects.any { it.contains(818, 915) })
        assertFalse(root.systemGestureExclusionRects.any { it.contains(1, 80) })
        val events = mutableListOf<Int>()
        // A WebView child that captures its pointer like the Area drawer's handle.
        val handle = object : View(host) {
            override fun onTouchEvent(event: MotionEvent): Boolean {
                events += event.actionMasked
                parent.requestDisallowInterceptTouchEvent(true)
                return true
            }
        }
        val content = root.getChildAt(0) as ViewGroup
        content.addView(handle)
        content.layout(0, 0, 822, 1830)
        handle.layout(0, 0, 822, 1830)
        host.swipe(start = 1f, dx = -340f)
        assertEquals(listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP), events)
        assertNull(ShadowDialog.getLatestDialog())
        events.clear()
        host.swipe(dy = 490f)
        assertEquals(listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP), events)
        assertNull(ShadowDialog.getLatestDialog())
        root.portal = false
        assertFalse(root.systemGestureExclusionRects.any { it.contains(1, 915) })
        events.clear()
        host.swipe()
        assertEquals(listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_CANCEL), events)
        assertTrue(ShadowDialog.getLatestDialog().isShowing)
    }

    @Test fun predictiveBackOnlyOpensSettingsFromTheRightAndCancellationClearsItsEdge() {
        val host = screen(true)
        host.testPin()
        val back = host.onBackPressedDispatcher
        val right = BackEventCompat(820f, 120f, 0f, BackEventCompat.EDGE_RIGHT)
        val left = BackEventCompat(1f, 120f, 0f, BackEventCompat.EDGE_LEFT)
        back.dispatchOnBackStarted(right)
        back.dispatchOnBackCancelled()
        assertNull(ShadowDialog.getLatestDialog())
        back.dispatchOnBackStarted(left)
        back.onBackPressed()
        assertNull(ShadowDialog.getLatestDialog())
        assertFalse(host.isFinishing)
        back.dispatchOnBackStarted(right)
        back.onBackPressed()
        assertNotNull(prompt().findViewById<View>(R.id.kiosk_pin))
        submitPin()
        settleDrawer()
        assertTrue(settingsPage().isShowing)
    }

    @Test fun phoneSystemRightBackOpensSettingsAndLeftBackNavigatesNormally() {
        val host = screen(false)
        val back = host.onBackPressedDispatcher
        back.dispatchOnBackStarted(BackEventCompat(820f, 120f, 0f, BackEventCompat.EDGE_RIGHT))
        back.onBackPressed()
        val drawer = settingsPage()
        drawer.dismiss()
        settleDrawer()
        assertFalse(host.isFinishing)
        back.dispatchOnBackStarted(BackEventCompat(1f, 120f, 0f, BackEventCompat.EDGE_LEFT))
        back.onBackPressed()
        assertTrue(host.isFinishing)
        assertFalse(drawer.isShowing)
    }

    @Test fun protectedKioskRequiresPinForSettingsBackAndOfflineOptions() {
        Verifier(app.getSharedPreferences("control_pin", 0)) { code, _ -> code }.set("1234", "0000000000000000")
        val kiosk = screen(true)
        fun cancel() {
            val dialog = ShadowDialog.getLatestDialog() as AlertDialog
            assertTrue(dialog.isShowing)
            assertTrue(dialog.window!!.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
            assertNull(dialog.findViewById<View>(R.id.device_settings_page))
            assertEquals(kiosk.getString(R.string.pin_ask), dialog.findViewById<TextView>(R.id.pinPrompt)!!.text)
            dialog.cancel()
            shadowOf(Looper.getMainLooper()).idle()
        }
        kiosk.swipe(start = 1f, dx = -300f)
        assertNull(ShadowDialog.getLatestDialog())
        kiosk.swipe()
        cancel()
        kiosk.controls()
        cancel()
        kiosk.onBackPressedDispatcher.onBackPressed()
        cancel()
        kiosk.findViewById<View>(R.id.options).performClick()
        cancel()
        assertEquals(true, store.read()?.display?.kiosk)
    }

    private fun prompt() = (ShadowDialog.getLatestDialog() as AlertDialog).also {
        assertTrue(it.isShowing)
        assertNull(it.findViewById<View>(R.id.device_settings_page))
    }

    @Test fun managedCornerShortcutStillStopsAtThePin() {
        val kiosk = screen(true, owner = true)
        kiosk.testPin()
        shadowOf(kiosk.getSystemService(ActivityManager::class.java))
            .setLockTaskModeState(ActivityManager.LOCK_TASK_MODE_LOCKED)
        repeat(5) { index ->
            assertNull(ShadowDialog.getLatestDialog())
            val time = 500L + index * 300
            for (type in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                val event = MotionEvent.obtain(time, time, type, 8f, 8f, 0)
                kiosk.dispatchTouchEvent(event)
                event.recycle()
            }
        }
        assertNotNull(prompt().findViewById<View>(R.id.kiosk_pin))
    }

    @Test fun enrollmentOnAScreenLockedDeviceDoesNotExposeSettingsBeforeAndroidConfirmation() {
        val kiosk = screen(true)
        val verifier = kiosk.testPin(enroll = false)
        shadowOf(kiosk.getSystemService(KeyguardManager::class.java)).apply {
            setIsKeyguardSecure(true)
            setIsDeviceSecure(true)
        }
        kiosk.controls()
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(verifier.enabled)
        assertNull(ShadowDialog.getLatestDialog())
    }

    @Test fun firstKioskEntryProtectsBothFieldsAndRequiresConfirmationAndARealUnlock() {
        val kiosk = screen(true)
        val verifier = kiosk.testPin(enroll = false)
        kiosk.controls()
        val dialog = prompt()
        val pin = dialog.findViewById<EditText>(R.id.kiosk_pin)!!
        val confirmation = dialog.findViewById<EditText>(R.id.confirmPin)!!
        for (field in listOf(pin, confirmation)) {
            assertTrue(field.transformationMethod is PasswordTransformationMethod)
            assertFalse(field.isSaveEnabled)
        }
        assertFalse(verifier.enabled)
        pin.setText("0123")
        pin.onEditorAction(EditorInfo.IME_ACTION_NEXT)
        assertTrue(confirmation.isFocused)
        confirmation.setText("0123")
        confirmation.onEditorAction(EditorInfo.IME_ACTION_DONE)
        val recovery = prompt()
        assertFalse(verifier.enabled)
        assertTrue(recovery.findViewById<TextView>(android.R.id.message)!!.text.contains(
            Regex("[0-9]{4}( [0-9]{4}){3}")))
        recovery.getButton(DialogInterface.BUTTON_POSITIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(verifier.enabled)
        assertTrue(pin.text.isEmpty() && confirmation.text.isEmpty())
        assertNotNull(prompt().findViewById<View>(R.id.kiosk_pin))
        submitPin("0123")
        val drawer = settingsPage()
        chooseSetting(R.id.openSettings, R.id.kioskMode)
        drawer.onBackPressedDispatcher.onBackPressed()
        assertNotNull(settingsPage().findViewById<View>(R.id.deviceControls))
        drawer.onBackPressedDispatcher.onBackPressed()
        settleDrawer()
        chooseSetting(R.id.settings_scrim)
        settleDrawer()
        assertFalse(drawer.isShowing)
        kiosk.controls()
        prompt().cancel()
        assertFalse(drawer.isShowing)
    }

    @Test fun invalidLengthAndMismatchAreCorrectableAndCancelledRecoveryDoesNotReplaceAPin() {
        val kiosk = screen(true)
        val verifier = kiosk.testPin()
        kiosk.controls()
        submitPin()
        chooseSetting(R.id.openSettings, R.id.kioskMode, R.id.pinSettings)
        val setup = prompt()
        for (pin in listOf("123", "12345678901")) {
            submitPin(pin)
            assertEquals(kiosk.getString(R.string.pin_length), setup.findViewById<TextInputLayout>(R.id.pinBox)!!.error)
        }
        val confirmation = setup.findViewById<EditText>(R.id.confirmPin)!!
        confirmation.setText("1234")
        submitPin("0123456789")
        assertEquals(kiosk.getString(R.string.pin_mismatch), setup.findViewById<TextInputLayout>(R.id.confirmBox)!!.error)
        assertEquals(10, setup.findViewById<EditText>(R.id.kiosk_pin)!!.length())
        assertTrue(confirmation.text.isEmpty())
        confirmation.setText("0123456789")
        setup.getButton(DialogInterface.BUTTON_POSITIVE).performClick()
        assertNotNull(prompt().findViewById<View>(android.R.id.message))
        prompt().cancel()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(verifier.check("4792", 10))
    }

    @Test fun cooldownBlocksAValidPinAndRecoveryUntilItExpiresThenBackRelocksTheDrawer() {
        val kiosk = screen(true)
        kiosk.testPin()
        kiosk.controls()
        val attempted = prompt()
        repeat(5) { submitPin("8888") }
        assertFalse(attempted.isShowing)
        kiosk.controls()
        kiosk.findViewById<View>(R.id.options).performClick()
        assertFalse(ShadowDialog.getLatestDialog().isShowing)
        app.getSharedPreferences("control_pin", 0).edit().putLong("until", System.currentTimeMillis() / 1000 - 1).apply()
        kiosk.controls()
        submitPin("1234567890123456")
        settleDrawer()
        val page = settingsPage()
        page.onBackPressedDispatcher.onBackPressed()
        settleDrawer()
        assertFalse(page.isShowing)
        kiosk.onBackPressedDispatcher.onBackPressed()
        assertNotNull(prompt().findViewById<View>(R.id.kiosk_pin))
    }

    @Test fun aBackgroundedKioskClosesTheDrawerAndAnyPinPrompt() {
        store.save(Configuration(site, DisplayMode(kiosk = true)))
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val kiosk = controller.get()
        kiosk.unlockSettings()
        val drawer = settingsPage()
        chooseSetting(R.id.openSettings, R.id.kioskMode, R.id.pinSettings)
        val editPin = prompt()
        controller.pause().stop()
        assertFalse(drawer.isShowing || editPin.isShowing)
        controller.restart().start().resume()
        kiosk.controls()
        assertNotNull(prompt().findViewById<View>(R.id.kiosk_pin))
        controller.pause().stop().destroy()
    }

    @Test fun returningHomeAlsoCancelsChildEditorsWithoutLeavingSettingsUnlocked() {
        store.save(Configuration(site, DisplayMode(kiosk = true)))
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val kiosk = controller.get()
        kiosk.unlockSettings()
        val drawer = settingsPage()
        chooseSetting(R.id.openSettings, R.id.deviceControls)
        assertNotNull(drawer.findViewById<View>(R.id.blankDisplay))
        assertEquals(Product.kiosk, drawer.findViewById<View>(R.id.wakeOnMotion) != null)
        chooseSetting(R.id.brightnessSetting)
        val editor = prompt()
        controller.newIntent(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME))
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(drawer.isShowing || editor.isShowing)
        kiosk.controls()
        assertNotNull(prompt().findViewById<View>(R.id.kiosk_pin))
        controller.pause().stop().destroy()
    }

    @Test fun cancellingNestedSetupReturnsToThePreviousPageOnlyDuringAnActiveSession() {
        val phone = screen(false)
        phone.controls()
        chooseSetting(R.id.openSettings, R.id.dashboardSettings, R.id.changeServer)
        phone.onBackPressedDispatcher.onBackPressed()
        assertNotNull(settingsPage().findViewById<View>(R.id.dashboardPath))
        settingsPage().dismiss()
        app.getSharedPreferences("installation", 0).edit().clear().commit() // separate installation
        store.save(Configuration(site, DisplayMode(kiosk = true), "sealed", installId = "fixture"))
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val kiosk = controller.get()
        kiosk.unlockSettings()
        chooseSetting(R.id.openSettings, R.id.sharingSettings, R.id.locationSettings)
        kiosk.onBackPressedDispatcher.onBackPressed()
        assertNotNull(settingsPage().findViewById<View>(R.id.locationSettings))
        chooseSetting(R.id.locationSettings)
        controller.newIntent(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME))
        shadowOf(Looper.getMainLooper()).idle()
        assertNotNull(kiosk.findViewById<View>(R.id.dashboardRoot))
        kiosk.controls()
        assertNotNull(prompt().findViewById<View>(R.id.kiosk_pin))
    }

    @Test fun unlockedKioskCanSetTheReturnDashboardButClosedSettingsCannotApply() {
        val kiosk = screen(true)
        kiosk.unlockSettings()
        val page = settingsPage()
        chooseSetting(R.id.openSettings, R.id.dashboardSettings, R.id.dashboardPath)
        val edit = prompt()
        val path = edit.findViewById<EditText>(R.id.path)!!
        val apply = edit.getButton(DialogInterface.BUTTON_POSITIVE)
        path.setText("https://another.example.org/")
        apply.performClick()
        assertEquals(site.url, store.read()?.dashboard?.url)
        path.setText("/smartqasa-portal")
        apply.performClick()
        assertEquals("/smartqasa-portal", store.read()?.dashboard?.path)
        assertEquals("fixture", store.read()?.installId)
        assertTrue(store.read()!!.display.kiosk)
        page.findViewById<View>(R.id.dashboardPath)!!.performClick()
        val stale = prompt()
        stale.findViewById<EditText>(R.id.path)!!.setText("/other")
        page.dismiss()
        stale.getButton(DialogInterface.BUTTON_POSITIVE).performClick()
        assertEquals("/smartqasa-portal", store.read()?.dashboard?.path)
    }

    @Test fun brightnessStartsAtAndroidAndPreviewsWithoutCommittingUntilApply() {
        val key = Settings.System.SCREEN_BRIGHTNESS
        Settings.System.putInt(app.contentResolver, key, 102)
        val kiosk = screen(true)
        kiosk.unlockSettings()
        val page = settingsPage()
        chooseSetting(R.id.openSettings, R.id.deviceControls)
        val loop = shadowOf(Looper.getMainLooper())
        fun edit(): SeekBar {
            page.findViewById<View>(R.id.brightnessSetting)!!.performClick()
            return checkNotNull(prompt().findViewById(R.id.brightnessSlider))
        }
        fun press(button: Int) {
            prompt().getButton(button).performClick()
            loop.idle()
        }
        fun assertLevel(expected: Int) {
            assertEquals(expected, store.read()!!.display.brightness)
            val level = if (expected == 0) -1f else expected / 100f
            assertEquals(level, kiosk.window.attributes.screenBrightness)
            assertEquals(level, page.window!!.attributes.screenBrightness)
            assertEquals(102, Settings.System.getInt(app.contentResolver, key))
        }

        assertEquals(40, edit().progress)
        press(DialogInterface.BUTTON_POSITIVE)
        assertLevel(0)
        val slider = edit()
        assertEquals(1, slider.min)
        slider.progress = 83
        assertEquals(0.83f, prompt().window!!.attributes.screenBrightness)
        assertEquals(0.83f, page.window!!.attributes.screenBrightness)
        assertEquals(0, store.read()!!.display.brightness)
        press(DialogInterface.BUTTON_NEGATIVE)
        assertLevel(0)
        edit().progress = 69
        press(DialogInterface.BUTTON_POSITIVE)
        assertLevel(69)
        val reopened = edit()
        assertEquals(69, reopened.progress)
        reopened.progress = 11
        prompt().cancel()
        loop.idle()
        assertLevel(69)
        edit()
        press(DialogInterface.BUTTON_NEUTRAL)
        assertLevel(0)
        assertTrue(store.read()!!.display.keepAwake)
    }

    @Test fun kioskSettingsCloseAfterFiveIdleMinutesAndInteractionRestartsTheTimer() {
        val kiosk = screen(true)
        kiosk.unlockSettings()
        val page = settingsPage()
        page.onWindowFocusChanged(true)
        val loop = shadowOf(Looper.getMainLooper())
        loop.idleFor(61, TimeUnit.SECONDS)
        assertTrue(page.isShowing)
        chooseSetting(R.id.openSettings, R.id.deviceControls)
        val down = MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, 2f, 2f, 0)
        page.dispatchTouchEvent(down)
        down.recycle()
        loop.idleFor(299, TimeUnit.SECONDS)
        assertTrue(page.isShowing)
        loop.idleFor(1, TimeUnit.SECONDS)
        assertFalse(page.isShowing)
        kiosk.controls()
        assertNotNull(prompt().findViewById<View>(R.id.kiosk_pin))
    }

    @Test fun managedKioskHasItsOwnUpdatePageAndRequiresSeparateConsent() {
        val kiosk = screen(true, owner = true)
        kiosk.testPin()
        kiosk.controls()
        submitPin()
        val page = settingsPage()
        chooseSetting(R.id.openSettings)
        assertNotNull(page.findViewById<View>(R.id.dashboardSettings))
        if (!Product.managed) {
            assertNull(page.findViewById<View>(R.id.viewUpdates))
            return
        }
        assertTrue(page.findViewById<View>(R.id.viewUpdates)!!.contentDescription.startsWith("Software updates"))
        chooseSetting(R.id.viewUpdates)
        assertEquals("Software updates", page.findViewById<TextView>(R.id.settings_title)!!.text.toString())
        val install = checkNotNull(page.findViewById<View>(R.id.installUpdate))
        assertEquals("Update now", install.contentDescription.toString())
        val labels = arrayListOf<View>()
        install.findViewsWithText(labels, "Update now", View.FIND_VIEWS_WITH_TEXT)
        assertEquals("Update now", (labels.single() as TextView).text.toString())
        assertTrue(page.findViewById<TextView>(R.id.updateStatus)!!.text.contains(BuildConfig.VERSION_NAME))
        assertNotNull(page.findViewById<View>(R.id.checkUpdate))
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
        page.findViewById<View>(R.id.installUpdate)!!.performClick()
        val confirm = prompt()
        assertEquals("Update software", confirm.findViewById<TextView>(androidx.appcompat.R.id.alertTitle)!!.text.toString())
        assertEquals("Update now", confirm.getButton(DialogInterface.BUTTON_POSITIVE).text.toString())
        confirm.getButton(DialogInterface.BUTTON_NEGATIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(confirm.isShowing)
        assertTrue(page.isShowing)
        page.onWindowFocusChanged(true)
        shadowOf(Looper.getMainLooper()).idleFor(299, TimeUnit.SECONDS)
        assertTrue(page.isShowing)
        shadowOf(Looper.getMainLooper()).idleFor(1, TimeUnit.SECONDS)
        assertFalse(page.isShowing)
    }
}
