package com.smartqasa.view.apps

import android.net.Uri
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
import com.smartqasa.view.R
import com.smartqasa.view.kiosk.*
import kotlinx.coroutines.*
import kotlin.coroutines.resume

internal class PackageControls(
    private val host: AppCompatActivity, private val protection: Protection, private val read: () -> Configuration?,
    private val save: (Configuration) -> Unit, private val active: () -> DeviceSettings?, private val reopen: () -> Unit,
) {
    private var pickerHome: Configuration? = null
    private val picker = host.registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        val home = pickerHome
        pickerHome = null
        if (uri?.scheme != "content" || home == null) return@registerForActivityResult
        // A full-screen Android picker can background and relock View. Never reopen a closed session silently.
        host.window.decorView.post {
            if (!eligible(home)) return@post
            val page = active()
            if (page != null && page.isShowing) prepare(page, home, uri, null)
            else protection.pin.authorize {
                if (eligible(home)) {
                    reopen()
                    active()?.let { prepare(it, home, uri, null) }
                }
            }
        }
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
        toggleRow(R.string.apk_remote, home.manageApps, R.id.remoteApps,
            when {
                !home.registered -> R.string.apk_remote_missing
                !home.secureHome -> R.string.apk_secure_needed
                else -> R.string.apk_remote_summary
            }, enabled = home.secureHome) {
            if (eligible(home) && active() === page && home.secureHome) {
                save(home.copy(manageApps = !home.manageApps))
                refresh()
            }
        }
        row(R.string.apk_link, id = R.id.webApk) { enter(page, home) }
        row(R.string.apk_file, id = R.id.localApk, detail = if (protection.locked) R.string.apk_file_locked else 0) {
            if (eligible(home) && !protection.locked) {
                pickerHome = home
                runCatching { picker.launch("application/vnd.android.package-archive") }
                    .onFailure { pickerHome = null; host.note(R.string.apk_error) }
            } else host.note(R.string.apk_file_locked)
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
        dialog.inControls(host)
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val link = field.text.toString().trim()
            if (runCatching { Sources.link(link) }.isFailure) field.error = host.getString(R.string.apk_blocked)
            else {
                dialog.dismiss()
                prepare(page, home, null, link)
            }
        }
        val timer = Handler(Looper.getMainLooper())
        timer.postDelayed({ if (dialog.isShowing) { dialog.dismiss(); page.dismiss() } }, 300_000)
    }

    private fun prepare(page: DeviceSettings, home: Configuration, uri: Uri?, url: String?) {
        fun current() = eligible(home) && page.isShowing && active() === page
        if (!current() || Build.VERSION.SDK_INT < 31) return
        val dialog = MaterialAlertDialogBuilder(host).setTitle(R.string.apk_section).setMessage(R.string.apk_working)
            .setNegativeButton(R.string.go_back, null).setPositiveButton(R.string.apk_install, null).show()
        val action = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
        action.isEnabled = false
        val job = host.lifecycleScope.launch {
            val work = PackageWork(host)
            try {
                withTimeout(300_000L) {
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
                    }
                }
            } catch (_: TimeoutCancellationException) {
                dialog.dismiss()
                page.dismiss()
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
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).visibility = android.view.View.GONE
            action.setText(R.string.close)
            action.isEnabled = true
            action.setOnClickListener { dialog.dismiss() }
            delay(45_000)
            dialog.dismiss()
        }
        dialog.inControls(host) { job.cancel() }
    }
}
