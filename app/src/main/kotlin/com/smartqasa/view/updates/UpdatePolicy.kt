package com.smartqasa.view.updates

import android.content.Context
import androidx.appcompat.app.AppCompatActivity
import com.smartqasa.view.Configuration
import com.smartqasa.view.kiosk.DeviceSettings
import com.smartqasa.view.mobile.Command
import com.smartqasa.view.mobile.Outcome

internal data class UpdateReport(val latest: String, val available: Boolean, val status: String,
    val channel: String, val automatic: Boolean, val remote: Boolean)

/** Play owns updates unless the managed source set supplies an implementation. */
internal interface UpdatePolicy {
    fun observe(host: AppCompatActivity, current: () -> Configuration?) {}
    fun schedule(context: Context, home: Configuration) {}
    fun changed(context: Context, previous: Configuration, home: Configuration) {}
    fun report(context: Context, home: Configuration): UpdateReport? = null
    fun settings(page: DeviceSettings, host: AppCompatActivity, home: Configuration, local: () -> Unit,
        withAccess: ((Configuration) -> Unit) -> Unit, save: (Configuration) -> Unit) {}
    fun command(context: Context, home: Configuration, command: Command,
        save: (Configuration) -> Unit): Outcome = Outcome.UNSUPPORTED
}
