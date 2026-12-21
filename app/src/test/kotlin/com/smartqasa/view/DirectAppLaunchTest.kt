package com.smartqasa.view

import android.app.ActivityManager
import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import com.smartqasa.view.kiosk.Protection
import com.smartqasa.view.kiosk.TabletApps
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37])
class DirectAppLaunchTest {
    private val reader = "org.example.reader"
    private val pm get() = RuntimeEnvironment.getApplication().packageManager

    private fun install(name: String, exported: Boolean = true, launcher: Boolean = true): ComponentName {
        val component = ComponentName(reader, "$reader.$name")
        val packages = shadowOf(pm)
        val info = packages.addActivityIfNotPresent(component)
        info.enabled = true
        info.exported = exported
        info.applicationInfo.enabled = true
        packages.addOrUpdateActivity(info)
        if (launcher) packages.addIntentFilterForActivity(component, IntentFilter(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
        })
        return component
    }

    // Start with no saved home, PIN, selections or per-app approvals on every product.
    private fun withHost(test: MainActivity.(TabletApps) -> Unit) {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup().windowFocusChanged(true)
        val host = controller.get()
        try {
            host.test(TabletApps(host, Protection(host) {}))
            assertNull(shadowOf(host).nextStartedActivity)
            assertFalse(ShadowDialog.getLatestDialog()?.isShowing == true)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    private fun MainActivity.launched(): ComponentName {
        val intent = assertNotNull(shadowOf(this).nextStartedActivity)
        assertEquals(Intent.ACTION_MAIN, intent.action)
        assertTrue(intent.hasCategory(Intent.CATEGORY_LAUNCHER))
        assertTrue(intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
        assertNull(intent.data)
        assertNull(intent.extras)
        return assertNotNull(intent.component)
    }

    @Test fun packageOpensItsInstalledLauncherDirectly() = withHost { apps ->
        assertFalse(apps.canOpen(reader))
        val target = install("Main")
        assertTrue(apps.canOpen(reader))
        apps.open("app://$reader") { true }
        assertEquals(target, launched())
        pm.setComponentEnabledSetting(target, PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            PackageManager.DONT_KILL_APP)
        assertFalse(apps.canOpen(reader))
        apps.open("app://$reader") { true }
    }

    @Test fun multipleLaunchersAllowThePackageAndHonorAnExplicitShortcut() = withHost { apps ->
        val main = install("Main")
        val shortcut = install("Library")
        apps.open("app://$reader") { true }
        assertTrue(launched() in setOf(main, shortcut))
        apps.open("app://$reader/${shortcut.className}") { true }
        assertEquals(shortcut, launched())
        apps.open("app://$reader/.Main") { true }
        assertEquals(main, launched())
    }

    @Test fun unavailableShortcutsNeverFallBackToAnotherActivity() = withHost { apps ->
        install("Main")
        install("Private", exported = false)
        install("NotALauncher", launcher = false)
        val disabled = install("Disabled")
        pm.setComponentEnabledSetting(disabled, PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            PackageManager.DONT_KILL_APP)
        for (name in listOf("Missing", "Private", "NotALauncher", "Disabled")) {
            apps.open("app://$reader/.$name") { true }
            assertNull(shadowOf(this).nextStartedActivity, name)
        }
        apps.open("app://org.example.missing") { true }
    }

    @Test fun aStalePageOrPinnedTaskCannotLaunchAnotherApp() = withHost { apps ->
        install("Main")
        apps.open("app://$reader") { false }
        assertNull(shadowOf(this).nextStartedActivity)
        var current = true
        apps.open("app://$reader") { current.also { current = false } }
        assertNull(shadowOf(this).nextStartedActivity)
        shadowOf(getSystemService(ActivityManager::class.java))
            .setLockTaskModeState(ActivityManager.LOCK_TASK_MODE_PINNED)
        apps.open("app://$reader") { true }
    }
}
