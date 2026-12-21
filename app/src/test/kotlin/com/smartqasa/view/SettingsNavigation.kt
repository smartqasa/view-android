package com.smartqasa.view

import android.view.View
import com.smartqasa.view.kiosk.DeviceSettings
import org.robolectric.shadows.ShadowDialog
import kotlin.test.assertTrue

internal fun settingsPage() = (ShadowDialog.getLatestDialog() as DeviceSettings).also { assertTrue(it.isShowing) }

internal fun chooseSetting(vararg ids: Int) {
    val page = settingsPage()
    ids.forEach { id ->
        val item = checkNotNull(page.findViewById<View>(id)) { "Missing setting " + page.context.resources.getResourceName(id) }
        assertTrue(item.isEnabled && item.isShown)
        item.performClick()
    }
}
