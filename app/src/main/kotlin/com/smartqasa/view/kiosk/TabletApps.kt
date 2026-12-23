package com.smartqasa.view.kiosk

import android.app.ActivityOptions
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import com.smartqasa.view.R

internal class TabletApps(private val host: AppCompatActivity, private val protection: Protection) {
    private val pm = host.packageManager
    private val prefs = host.getSharedPreferences("app_choices", Context.MODE_PRIVATE)
    private val durations = listOf(15, 30, 60, 120, 240)
    private val minutes get() = prefs.getInt("return", 60).takeIf { it in durations } ?: 60

    init {
        // Older versions stored per-home app selections alongside the return timer.
        val obsolete = prefs.all.keys.filter { '|' in it }
        if (obsolete.isNotEmpty()) prefs.edit { obsolete.forEach { remove(it) } }
    }

    fun resume() = AppReturn.end(host)

    fun rows(page: DeviceSettings) = with(page) {
        if (protection.lock.owned) row(R.string.app_return_timer,
            host.getString(R.string.app_return_duration, minutes), R.id.returnTimer, R.string.app_return_hint) {
            host.menu(R.string.app_return_timer, durations.map { duration ->
                host.getString(R.string.app_return_duration, duration) to {
                    prefs.edit { putInt("return", duration) }
                    page.refresh()
                }
            })
        }
    }

    // Resolve the installed app at the tap, including immediately after an install or update.
    private fun resolve(link: AppLink): Intent? {
        if (link.app == host.packageName) return null
        val main = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(link.app)
        val browse = link.data?.let {
            Intent(Intent.ACTION_VIEW, it.toUri()).addCategory(Intent.CATEGORY_BROWSABLE).setPackage(link.app)
        }
        val handlers = browse?.let {
            pm.queryIntentActivities(it, PackageManager.MATCH_DEFAULT_ONLY).map { result -> result.activityInfo.name }
        }
        val launcher = pm.queryIntentActivities(main, 0).firstOrNull { result ->
            val info = result.activityInfo
            info.packageName == link.app && info.exported && info.enabled && info.applicationInfo.enabled &&
                (info.permission == null || host.checkSelfPermission(info.permission) == PackageManager.PERMISSION_GRANTED) &&
                (link.component == null || info.name == link.component) &&
                (handlers == null || info.name in handlers)
        }?.activityInfo ?: return null
        val target = ComponentName(launcher.packageName, launcher.name)
        return browse?.setComponent(target) ?: Intent.makeMainActivity(target)
    }

    fun canOpen(app: String) = resolve(AppLink(app, null)) != null

    fun open(url: String, current: () -> Boolean) {
        if (!current()) return
        val request = AppLink.parse(url)?.let(::resolve) ?: return host.note(R.string.app_missing)
        if (!current() || !host.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) ||
            protection.pin.showing) return
        launch(request)
    }

    fun openPlayStore(): Boolean {
        val request = resolve(AppLink("com.android.vending", null))
        if (request == null) {
            host.note(R.string.play_store_unavailable)
            return false
        }
        if (protection.lock.managed && Build.VERSION.SDK_INT < 30) {
            host.note(R.string.play_store_protected)
            return false
        }
        return launch(request)
    }

    fun openAndroidSettings(): Boolean {
        val request = Intent(Settings.ACTION_SETTINGS)
        val target = pm.resolveActivity(request, PackageManager.MATCH_SYSTEM_ONLY or
            PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo
        if (target == null || !target.exported || !target.enabled) {
            host.note(R.string.android_settings_unavailable)
            return false
        }
        return launch(request.setClassName(target.packageName, target.name))
    }

    private fun launch(request: Intent): Boolean {
        request.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching {
            check(!protection.lock.pinned && !protection.lock.changing)
            if (protection.locked) {
                if (Build.VERSION.SDK_INT < 30) error("Android 11 required")
                AppReturn.begin(host, protection.lock, checkNotNull(request.component).packageName, minutes)
                host.startActivity(request, ActivityOptions.makeBasic().setLockTaskEnabled(true).toBundle())
                Toast.makeText(host, host.getString(R.string.app_return_note, minutes), Toast.LENGTH_LONG).show()
            } else host.startActivity(request)
        }.onFailure { resume(); host.note(R.string.app_launch_disabled) }.isSuccess
    }
}
