package com.smartqasa.view.apps

import androidx.appcompat.app.AppCompatActivity
import com.smartqasa.view.Configuration
import com.smartqasa.view.kiosk.DeviceSettings
import com.smartqasa.view.kiosk.Protection
import com.smartqasa.view.kiosk.TabletApps

@Suppress("UNUSED_PARAMETER")
internal class PackageControls(host: AppCompatActivity, protection: Protection, read: () -> Configuration?,
    save: (Configuration) -> Unit, apps: TabletApps, active: () -> DeviceSettings?) {
    fun rows(page: DeviceSettings) = Unit
}
