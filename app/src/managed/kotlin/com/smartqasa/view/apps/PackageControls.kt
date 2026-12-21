package com.smartqasa.view.apps

import android.net.Uri
import android.app.KeyguardManager
import android.content.*
import android.content.pm.ApplicationInfo
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.text.format.Formatter
import android.widget.EditText
import android.widget.FrameLayout
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.smartqasa.view.Configuration
import com.smartqasa.view.ManagedGrant
import com.smartqasa.view.R
import com.smartqasa.view.kiosk.*
import kotlinx.coroutines.*
import kotlin.coroutines.resume

internal class PackageControls(
    private val host: AppCompatActivity, private val protection: Protection, private val read: () -> Configuration?,
    private val save: (Configuration) -> Unit, private val apps: TabletApps, private val active: () -> DeviceSettings?,
) {
    private var pickerHome: Configuration? = null
    private var ticket: PickerSession? = null
    private val interrupt = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) { ticket?.revoke() }
    }
    private fun clearPicker() {
        if (ticket != null) host.unregisterReceiver(interrupt)
        ticket = null
        pickerHome = null
    }

    init {
        host.addOnNewIntentListener { ticket?.revoke() }
        host.lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onDestroy(owner: LifecycleOwner) = clearPicker()
            override fun onResume(owner: LifecycleOwner) {
                // Activity results are delivered before resume. An unrelated resume ends the trip.
                if (pickerHome != null) clearPicker()
            }
        })
    }

    private val picker = host.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val home = pickerHome
        val session = ticket
        clearPicker()
        val uri = result.data?.data
        if (result.resultCode != android.app.Activity.RESULT_OK || uri?.scheme != "content" ||
            home == null || session == null) return@registerForActivityResult
        host.window.decorView.post {
            if (!eligible(home) || protection.locked) return@post
            val direct = session.take(SystemClock.elapsedRealtime(), true,
                !host.getSystemService(KeyguardManager::class.java).isDeviceLocked &&
                    host.getSystemService(PowerManager::class.java).isInteractive,
                uri.authority in setOf("com.android.externalstorage.documents",
                    "com.android.providers.downloads.documents", "com.android.providers.media.documents"))
            if (direct) {
                // Restore only this APK review, never the drawer or a general-purpose PIN grant.
                prepare(null, home, uri, null)
            } else protection.pin.authorize {
                if (eligible(home)) prepare(null, home, uri, null)
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun chooseFile(page: DeviceSettings, home: Configuration) {
        if (!eligible(home) || protection.locked || !page.isShowing) return host.note(R.string.apk_file_locked)
        val request = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
            .setType("application/vnd.android.package-archive").putExtra(Intent.EXTRA_LOCAL_ONLY, true)
        val resolver = host.packageManager.resolveActivity(request, android.content.pm.PackageManager.MATCH_SYSTEM_ONLY)
            ?.activityInfo
        if (resolver == null || resolver.applicationInfo.flags and ApplicationInfo.FLAG_SYSTEM == 0)
            return host.note(R.string.apk_error)
        request.setClassName(resolver.packageName, resolver.name)
        clearPicker()
        val filter = IntentFilter(Intent.ACTION_SCREEN_OFF).apply { addAction(Intent.ACTION_CLOSE_SYSTEM_DIALOGS) }
        ContextCompat.registerReceiver(host, interrupt, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        pickerHome = home
        ticket = PickerSession(SystemClock.elapsedRealtime())
        runCatching { picker.launch(request) }.onFailure { clearPicker(); host.note(R.string.apk_error) }
    }

    private fun eligible(home: Configuration) = home.display.kiosk && owner(host) &&
        protection.pin.verifier.enabled && host.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
        read()?.let(home::sameDelivery) == true

    fun rows(page: DeviceSettings) = with(page) {
        val home = read() ?: return@with
        section(R.string.apk_section)
        if (!owner(host)) {
            status { host.getString(R.string.apk_requirements) }
            return@with
        }
        val waiting = ManagedGrant.APPS in home.pending
        toggleRow(R.string.apk_remote, waiting || home.manageApps, R.id.remoteApps,
            when {
                waiting -> R.string.awaiting_local
                !home.registered -> R.string.apk_remote_missing
                !home.secureHome && !home.localAccess -> R.string.apk_route_needed
                home.localApps || home.localAccess && !home.manageApps -> R.string.apk_remote_local
                home.localAccess -> R.string.apk_secure_grant
                else -> R.string.apk_remote_summary
            }, enabled = waiting || home.secureHome || home.localAccess) {
            if (eligible(home) && active() === page && (waiting || home.secureHome || home.localAccess)) {
                save(if (waiting) home.copy(pending = home.pending - ManagedGrant.APPS)
                    else home.copy(manageApps = !home.manageApps))
                refresh()
            }
        }
        row(R.string.apk_link, id = R.id.webApk) { enter(page, home) }
        row(R.string.apk_file, id = R.id.localApk, detail = if (protection.locked) R.string.apk_file_locked else 0) {
            chooseFile(page, home)
        }
    }

    private fun enter(page: DeviceSettings, home: Configuration) {
        val field = EditText(host).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setSingleLine()
            setHint(R.string.apk_link_hint)
            isSaveEnabled = false
        }
        val pad = (24 * host.resources.displayMetrics.density).toInt()
        val panel = FrameLayout(host).apply { setPadding(pad, pad / 2, pad, 0); addView(field) }
        val dialog = MaterialAlertDialogBuilder(host).setTitle(R.string.apk_link).setView(panel)
            .setPositiveButton(R.string.apk_load, null).setNegativeButton(R.string.go_back, null).show()
        val timer = Handler(Looper.getMainLooper())
        dialog.inControls(host) { timer.removeCallbacksAndMessages(null) }
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val link = field.text.toString().trim()
            if (runCatching { Sources.link(link) }.isFailure) field.error = host.getString(R.string.apk_blocked)
            else {
                dialog.dismiss()
                prepare(page, home, null, link)
            }
        }
        timer.postDelayed({ if (dialog.isShowing) { dialog.dismiss(); page.dismiss() } }, SETTINGS_TIMEOUT_MS)
    }

    private fun prepare(page: DeviceSettings?, home: Configuration, uri: Uri?, url: String?) {
        fun current() = eligible(home) && (if (page == null) !protection.locked else page.isShowing && active() === page)
        if (!current() || Build.VERSION.SDK_INT < 31) return
        val dialog = MaterialAlertDialogBuilder(host).setTitle(R.string.apk_section).setMessage(R.string.apk_working)
            .setNegativeButton(R.string.go_back, null).setPositiveButton(R.string.apk_install, null).show()
        val action = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
        action.isEnabled = false
        val job = host.lifecycleScope.launch {
            val work = PackageWork(host)
            var installed: String? = null
            try {
                withTimeout(SETTINGS_TIMEOUT_MS) {
                    temporaryApk(host) { file ->
                        if (url != null) Sources.download(url, file)
                        else withContext(Dispatchers.IO) {
                            val stream = host.contentResolver.openInputStream(checkNotNull(uri)) ?: throw Refusal("invalid")
                            stream.use { Sources.copy(it, file) }
                        }
                        val info = withContext(Dispatchers.IO) { work.inspect(file) }
                        if (!current()) return@temporaryApk
                        dialog.setMessage(host.getString(R.string.apk_review, info.app, info.version, info.code,
                            Formatter.formatShortFileSize(host, info.size), info.signer, info.digest))
                        suspendCancellableCoroutine { ready ->
                            action.isEnabled = true
                            action.setOnClickListener {
                                action.isEnabled = false
                                if (ready.isActive) ready.resume(Unit)
                            }
                        }
                        if (!current()) return@temporaryApk
                        dialog.setCancelable(false)
                        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).isEnabled = false
                        dialog.setMessage(host.getString(R.string.apk_installing))
                        work.install(file, info, ::current) {}
                        dialog.setMessage(host.getString(R.string.apk_installed, info.app, info.version))
                        installed = info.app
                    }
                }
            } catch (_: TimeoutCancellationException) {
                dialog.dismiss()
                page?.dismiss()
                host.note(R.string.apk_unconfirmed)
                return@launch
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                val message = when ((e as? Refusal)?.reason) {
                    "invalid" -> R.string.apk_invalid
                    "blocked" -> R.string.apk_blocked
                    "mismatch" -> R.string.apk_mismatch
                    "too_large" -> R.string.apk_large
                    "downgrade" -> R.string.apk_old
                    "network" -> R.string.apk_network
                    else -> if (e is java.io.IOException && e !is Refusal) R.string.apk_network else R.string.apk_error
                }
                dialog.setMessage(host.getString(message))
            }
            if (!current()) { dialog.dismiss(); return@launch }
            dialog.setCancelable(true)
            dialog.showInstallResult(installed, apps, ::current) { page?.dismiss() }
            delay(45_000)
            dialog.dismiss()
        }
        dialog.inControls(host) { job.cancel() }
    }
}

internal fun AlertDialog.showInstallResult(installed: String?, apps: TabletApps,
    current: () -> Boolean, closeSettings: () -> Unit) {
    val action = getButton(AlertDialog.BUTTON_POSITIVE)
    val back = getButton(AlertDialog.BUTTON_NEGATIVE)
    action.isEnabled = true
    if (installed == null || !apps.canOpen(installed)) {
        back.visibility = android.view.View.GONE
        action.setText(if (installed == null) R.string.close else R.string.apk_done)
        action.setOnClickListener { dismiss() }
        return
    }
    back.isEnabled = true
    back.setText(R.string.apk_done)
    action.setText(R.string.apk_open)
    action.setOnClickListener {
        if (isShowing && current()) {
            apps.open("app://$installed", current)
            closeSettings()
        }
        dismiss()
    }
}
