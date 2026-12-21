package com.smartqasa.view.kiosk

import android.app.ActivityOptions
import android.content.*
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.os.Build
import android.text.TextUtils
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.smartqasa.view.Configuration
import com.smartqasa.view.Product
import com.smartqasa.view.R
import java.security.MessageDigest

/** Launcher grants never leave this installation and bind one home, activity and signing key. */
internal class TabletApps(private val host: AppCompatActivity, private val protection: Protection,
    private val read: () -> Configuration?) {
    private val pm = host.packageManager
    private val prefs = host.getSharedPreferences("app_choices", Context.MODE_PRIVATE)
    private val durations = listOf(15, 30, 60, 120, 240)
    private val minutes get() = prefs.getInt("return", 60).takeIf { it in durations } ?: 60
    private val authorized get() = !Product.kiosk || protection.pin.verifier.enabled
    private fun scope() = read()?.takeIf { it.display.kiosk == Product.kiosk }?.let {
        it.dashboard.origin + "|" + it.installId.orEmpty() + "|"
    }
    private fun key(target: ComponentName) = scope() + target.flattenToString()
    private fun approved(): List<ComponentName> {
        val prefix = scope() ?: return emptyList()
        return prefs.all.keys.filter { it.startsWith(prefix) }
            .mapNotNull { ComponentName.unflattenFromString(it.substringAfterLast('|')) }
    }

    fun resume() = AppReturn.end(host)

    private fun ActivityInfo.target() = ComponentName(packageName, name)
    private fun ActivityInfo.title() = loadLabel(pm).toString().replace(Regex("\\p{C}"), "").take(60)
    private fun launchers(pkg: String? = null) = pm.queryIntentActivities(
        Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(pkg), 0
    ).map { it.activityInfo }.filter {
        it.enabled && it.exported && it.applicationInfo.enabled && it.permission == null &&
            it.packageName !in setOf(host.packageName, "com.smartqasa.view", "com.smartqasa.view.kiosk",
                "com.android.settings", "com.android.systemui", "com.android.vending",
                "com.google.android.permissioncontroller", "com.android.permissioncontroller",
                "com.android.packageinstaller", "com.google.android.packageinstaller") &&
            AppLink.parse("app://" + it.target().flattenToString()) != null
    }.distinctBy { it.target() }

    @Suppress("DEPRECATION")
    private fun signer(pkg: String): String? = runCatching {
        val signature = if (Build.VERSION.SDK_INT >= 28)
            pm.getPackageInfo(pkg, PackageManager.GET_SIGNING_CERTIFICATES).signingInfo?.apkContentsSigners
        else pm.getPackageInfo(pkg, PackageManager.GET_SIGNATURES).signatures
        signature?.singleOrNull()?.let {
            MessageDigest.getInstance("SHA-256").digest(it.toByteArray()).toHexString()
        }
    }.getOrNull()

    private fun valid(target: ComponentName) = scope() != null && authorized &&
        signer(target.packageName)?.let { it == prefs.getString(key(target), null) } == true &&
        launchers(target.packageName).any { it.target() == target }

    fun rows(page: DeviceSettings) = with(page) {
        row(R.string.choose_app, id = R.id.chooseApp) {
            val initial = scope() ?: return@row
            val choices = launchers().sortedBy { it.title().lowercase() }
            if (choices.isEmpty()) host.note(R.string.app_missing)
            else host.menu(R.string.pick_app, choices.map { info ->
                (info.title() + "\n" + info.target().flattenToShortString()) to { choose(info, page, initial) }
            })
        }
        row(R.string.approved_apps, host.getString(R.string.approved_count, approved().size), R.id.approvedApps) {
            val list = approved().sortedBy { it.packageName }
            if (list.isEmpty()) host.note(R.string.app_none)
            else host.menu(R.string.approved_apps, list.map { target ->
                val label = runCatching { pm.getActivityInfo(target, 0).title() }.getOrNull()
                ((label ?: target.className) + "\n" + target.packageName) to { details(target, page) }
            })
        }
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

    private fun choose(info: ActivityInfo, page: DeviceSettings, initial: String) {
        val target = info.target()
        val digest = signer(info.packageName) ?: return host.note(R.string.app_missing)
        if (initial != scope() || !authorized || !page.isShowing) return
        prefs.edit { putString(key(target), digest) }
        page.refresh()
        details(target, page)
    }

    private fun details(target: ComponentName, page: DeviceSettings) {
        val link = "app://" + target.flattenToString()
        val initial = scope() ?: return
        val options = listOf(R.string.app_launch, R.string.app_copy, R.string.app_revoke)
        val title = runCatching { pm.getActivityInfo(target, 0).title() }.getOrNull()
        val header = LinearLayout(host).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (24 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad, pad, 0)
            addView(TextView(context).apply {
                text = title?.takeIf { it.isNotBlank() } ?: target.packageName
                textSize = 21f
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                setTextColor(context.getColor(R.color.ink))
            })
            addView(TextView(context).apply {
                text = target.flattenToShortString()
                textSize = 14f
                maxLines = 3
                ellipsize = TextUtils.TruncateAt.END
                setPadding(0, pad / 4, 0, 0)
                setTextColor(context.getColor(R.color.secondary_text))
            })
        }
        MaterialAlertDialogBuilder(host).setCustomTitle(header)
            .setItems(options.map { host.getString(it) }.toTypedArray()) { _, index ->
                if (initial != scope() || !page.isShowing) return@setItems
                when (index) {
                    0 -> open(link) { initial == scope() && page.isShowing }
                    1 -> host.getSystemService(ClipboardManager::class.java)
                        .setPrimaryClip(ClipData.newPlainText("App link", link))
                    2 -> { prefs.edit { remove(key(target)) }; page.refresh() }
                }
            }.setNegativeButton(R.string.close, null).show().inControls(host)
    }

    private fun intent(link: AppLink, target: ComponentName): Intent {
        check(valid(target))
        if (link.data == null) return Intent.makeMainActivity(target)
        val request = Intent(Intent.ACTION_VIEW, link.data.toUri()).addCategory(Intent.CATEGORY_BROWSABLE)
            .setPackage(target.packageName)
        check(pm.queryIntentActivities(request, PackageManager.MATCH_DEFAULT_ONLY)
            .any { it.activityInfo.target() == target })
        return request.setComponent(target)
    }

    fun open(url: String, current: () -> Boolean) {
        if (!current()) return
        val link = AppLink.parse(url) ?: return host.note(R.string.app_missing)
        val target = approved().singleOrNull {
            it.packageName == link.app && (link.component == null || it.className == link.component)
        } ?: return host.note(R.string.app_missing)
        if (!valid(target)) return host.note(R.string.app_missing)
        fun launch() {
            if (!current() || !host.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) ||
                protection.pin.showing) return
            runCatching {
                val request = intent(link, target).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                check(!protection.lock.pinned && !protection.lock.changing)
                if (protection.locked) {
                    if (Build.VERSION.SDK_INT < 30) error("Android 11 required")
                    AppReturn.begin(host, protection.lock, target.packageName, minutes)
                    host.startActivity(request, ActivityOptions.makeBasic().setLockTaskEnabled(true).toBundle())
                    Toast.makeText(host, host.getString(R.string.app_return_note, minutes), Toast.LENGTH_LONG).show()
                } else host.startActivity(request)
            }.onFailure { resume(); host.note(R.string.app_launch_disabled) }
        }
        launch()
    }
}
