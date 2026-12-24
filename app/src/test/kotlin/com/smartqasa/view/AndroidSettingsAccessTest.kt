package com.smartqasa.view

import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.provider.Settings
import android.view.View
import android.webkit.ValueCallback
import android.webkit.WebView
import com.smartqasa.view.browser.readAndroidSettingsAccess
import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.kiosk.DeviceSettings
import com.smartqasa.view.kiosk.Protection
import com.smartqasa.view.kiosk.TabletApps
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37])
class AndroidSettingsAccessTest {
    private val home = checkNotNull(Dashboard.forSetup("https://home.example.org/smartqasa-dash"))

    @Test fun checkAtDisplayAndTapAndIgnoreResponsesAfterLeavingSettings() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val pending = mutableListOf<(Boolean) -> Unit>()
        var launches = 0
        val dialog = DeviceSettings(controller.get(), false) {
            systemSettings({ pending.add(it) }) { launches++ }
        }
        try {
            dialog.show()
            assertTrue(pending.isEmpty())
            dialog.openSetting(R.id.openSettings)
            fun row() = checkNotNull(dialog.findViewById<View>(R.id.androidSettings))
            fun reply(value: Boolean) = pending.removeAt(0).invoke(value)
            assertEquals(View.GONE, row().visibility)
            reply(false)
            assertEquals(View.GONE, row().visibility)
            dialog.refresh()
            reply(true)
            assertEquals(View.VISIBLE, row().visibility)
            row().performClick()
            reply(false)
            assertEquals(0, launches)
            assertEquals(View.GONE, row().visibility)
            dialog.refresh()
            reply(true)
            row().performClick()
            dialog.onBackPressedDispatcher.onBackPressed()
            reply(true)
            assertEquals(0, launches)
            dialog.openSetting(R.id.openSettings)
            reply(true)
            row().performClick()
            reply(true)
            assertEquals(1, launches)
        } finally {
            dialog.dismiss()
            controller.pause().stop().destroy()
        }
    }

    @Test fun tabletShortcutIgnoresStaleAccessAndRechecksTheUnlockedDrawerOnTap() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val pending = mutableListOf<(Boolean) -> Unit>()
        var launches = 0
        val dialog = DeviceSettings(controller.get(), true) {
            systemSettings({ pending.add(it) }, drawer = true) { launches++ }
            drawerAction(R.string.tablet_exit, R.drawable.ic_exit, R.id.exitView) {}
        }
        try {
            dialog.show()
            settleDrawer()
            fun row() = checkNotNull(dialog.findViewById<View>(R.id.androidSettings))
            fun grant() = pending.last().invoke(true)
            assertEquals(View.GONE, row().visibility)
            grant()
            assertEquals(View.VISIBLE, row().visibility)
            row().performClick()
            val beforeRefresh = pending.last()
            dialog.refresh()
            beforeRefresh(true)
            assertEquals(View.GONE, row().visibility)
            grant()
            row().performClick()
            pending.last().invoke(false)
            assertEquals(View.GONE, row().visibility)
            dialog.refresh()
            grant()
            row().performClick()
            dialog.openSetting(R.id.openSettings)
            grant()
            assertTrue(dialog.findViewById<View>(R.id.androidSettings) == null)
            assertEquals(0, launches)
            dialog.onBackPressedDispatcher.onBackPressed()
            grant()
            row().performClick()
            assertEquals(0, launches)
            grant()
            assertEquals(1, launches)
            row().performClick()
            dialog.dismiss()
            grant()
            assertEquals(1, launches)
        } finally {
            dialog.dismiss()
            controller.pause().stop().destroy()
        }
    }

    @Test fun localShortcutTargetsAndroidSystemSettingsWithoutDataOrExtras() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        try {
            val component = ComponentName("com.android.settings", "com.android.settings.Settings")
            val manager = shadowOf(activity.packageManager)
            val info = manager.addActivityIfNotPresent(component)
            info.exported = true
            info.enabled = true
            info.applicationInfo.enabled = true
            info.applicationInfo.flags = info.applicationInfo.flags or ApplicationInfo.FLAG_SYSTEM
            manager.addOrUpdateActivity(info)
            manager.addIntentFilterForActivity(component, IntentFilter(Settings.ACTION_SETTINGS).apply {
                addCategory(Intent.CATEGORY_DEFAULT)
            })
            val apps = TabletApps(activity, Protection(activity) {})
            assertTrue(apps.openAndroidSettings())
            val launched = checkNotNull(shadowOf(activity).nextStartedActivity)
            assertEquals(Settings.ACTION_SETTINGS, launched.action)
            assertEquals(component, launched.component)
            assertTrue(launched.data == null && launched.extras == null)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test fun onlyACurrentSameHomeDocumentCanAnswer() {
        var source: String? = home.url
        var current = true
        val responses = mutableListOf<Boolean>()
        val reads = mutableListOf<ValueCallback<String>>()
        val page = object : WebView(RuntimeEnvironment.getApplication()) {
            override fun getUrl() = source
            override fun evaluateJavascript(script: String, callback: ValueCallback<String>?) {
                reads.add(checkNotNull(callback))
            }
        }
        fun query() = readAndroidSettingsAccess(page, home, { current }) { responses.add(it) }
        try {
            for (url in listOf(null, home.origin + "/auth/authorize", "https://another.example.org/lovelace")) {
                source = url
                query()
            }
            source = home.url
            current = false
            query()
            assertEquals(List(4) { false }, responses)
            assertTrue(reads.isEmpty())
            current = true
            responses.clear()
            for (value in listOf("true", "false", "null", "\"true\"", "1")) {
                query()
                reads.removeAt(0).onReceiveValue(value)
            }
            query()
            source = home.origin + "/lovelace"
            reads.removeAt(0).onReceiveValue("true")
            query()
            current = false
            reads.removeAt(0).onReceiveValue("true")
            assertEquals(listOf(true, false, false, false, false, false, false), responses)
        } finally {
            page.destroy()
        }
    }
}
