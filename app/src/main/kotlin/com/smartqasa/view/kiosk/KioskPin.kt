package com.smartqasa.view.kiosk

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import android.view.WindowManager
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.smartqasa.view.R
import com.smartqasa.view.databinding.KioskPinBinding
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.KeyGenerator
import javax.crypto.Mac
import javax.crypto.SecretKey

/** Local-only verifiers. A non-exportable, per-install key protects the short PIN. */
private fun verifyTag(value: String, create: Boolean): String {
    val alias = "view.kiosk"
    val provider = "AndroidKeyStore"
    val store = KeyStore.getInstance(provider).apply { load(null) }
    val key = store.getKey(alias, null) as? SecretKey ?: run {
        check(create)
        val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN)
            .setDigests(KeyProperties.DIGEST_SHA256).build()
        KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_HMAC_SHA256, provider)
            .apply { init(spec) }.generateKey()
    }
    return Base64.encodeToString(Mac.getInstance("HmacSHA256").apply { init(key) }
        .doFinal(value.toByteArray()), Base64.NO_WRAP)
}

private val kioskPin = Regex("[0-9]{4,10}")

internal class Verifier(
    private val prefs: SharedPreferences,
    private val tag: (String, Boolean) -> String = ::verifyTag,
) {
    val enabled get() = prefs.contains("pin")
    fun set(pin: String, recovery: String): Boolean {
        require(kioskPin.matches(pin) && recovery.matches(Regex("[0-9]{16}")))
        return prefs.edit().clear().putString("pin", tag(pin, true))
            .putString("recovery", tag(recovery, false)).commit()
    }
    fun clear() = prefs.edit().clear().commit()
    fun waiting(now: Long) = (prefs.getLong("until", 0) - now).coerceIn(0, 300)
    fun check(code: String, now: Long): Boolean {
        if (!enabled || waiting(now) > 0) return false
        val key = if (code.length == 16) "recovery" else "pin"
        val expected = prefs.getString(key, null) ?: return false
        if (MessageDigest.isEqual(expected.toByteArray(), tag(code, false).toByteArray())) {
            return prefs.edit().remove("errors").remove("until").commit()
        }
        val count = prefs.getInt("errors", 0) + 1
        // Persist failed attempts before another PIN can be tried, including across a restart.
        val delay = when { count >= 10 -> 300; count >= 5 -> 30; else -> 0 }
        check(prefs.edit().putInt("errors", count).putLong("until", now + delay).commit())
        return false
    }
}

internal class KioskPin(private val activity: AppCompatActivity) {
    val verifier = Verifier(activity.getSharedPreferences("control_pin", Context.MODE_PRIVATE))
    private var active: AlertDialog? = null
    private var afterCredential: (() -> Unit)? = null
    val showing get() = active?.isShowing == true || afterCredential != null

    fun dismiss() {
        afterCredential = null
        active?.dismiss()
        active = null
    }

    // Only for the initial setup on a tablet with a system screen lock. Android verifies
    // that credential. A result can never replace an existing PIN or authorize settings.
    private val credential = activity.activityResultRegistry.register(
        "view.firstKioskPin", ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val then = afterCredential
        afterCredential = null
        if (result.resultCode == Activity.RESULT_OK && then != null && !verifier.enabled &&
            !activity.isFinishing && !activity.isDestroyed) enroll { authorize(then) }
    }

    @Suppress("DEPRECATION")
    private fun firstPin(then: () -> Unit) {
        val lock = activity.getSystemService(KeyguardManager::class.java)
        if (!lock.isDeviceSecure) return enroll { authorize(then) }
        val confirm = lock.createConfirmDeviceCredentialIntent(activity.getString(R.string.pin_new),
            activity.getString(R.string.pin_device_confirm)) ?: return activity.note(R.string.not_supported)
        afterCredential = then
        runCatching { credential.launch(confirm) }.onFailure {
            afterCredential = null
            activity.note(R.string.not_supported)
        }
    }

    private fun show(dialog: AlertDialog, onClose: () -> Unit = {}) {
        active = dialog
        dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        dialog.show()
        dialog.inControls(activity) {
            if (active === dialog) active = null
            onClose()
        }
    }

    private fun now() = System.currentTimeMillis() / 1000

    private fun waiting(): Boolean {
        val wait = verifier.waiting(now())
        if (wait == 0L) return false
        android.widget.Toast.makeText(activity, activity.resources.getQuantityString(
            R.plurals.pin_wait, wait.toInt(), wait), android.widget.Toast.LENGTH_LONG).show()
        return true
    }

    fun authorize(then: () -> Unit) {
        if (showing) return
        if (!verifier.enabled) return firstPin(then)
        if (!waiting()) prompt(setup = false, then)
    }

    fun enroll(afterSave: (() -> Unit)? = null) {
        if (!showing) prompt(setup = true, afterSave)
    }

    private fun prompt(setup: Boolean, success: (() -> Unit)?) {
        val replacing = verifier.enabled
        val ui = KioskPinBinding.inflate(activity.layoutInflater)
        val title = when {
            !setup -> R.string.pin_title
            replacing -> R.string.pin_replace
            else -> R.string.pin_new
        }
        ui.pinPrompt.setText(if (setup) R.string.pin_setup else R.string.pin_ask)
        ui.confirmBox.isVisible = setup
        val first = ui.kioskPin
        val second = ui.confirmPin
        if (setup) first.imeOptions = EditorInfo.IME_ACTION_NEXT or
            EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        first.doAfterTextChanged { ui.pinBox.error = null }
        second.doAfterTextChanged { ui.confirmBox.error = null }
        val dialog = MaterialAlertDialogBuilder(activity)
            .setTitle(title).setView(ui.root).setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(if (setup) R.string.pin_continue else R.string.pin_unlock, null).create()
        first.requestFocus()
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
        show(dialog) {
            first.text?.clear()
            second.text?.clear()
        }
        // Read both live fields synchronously. Do not replace the window under the
        // keypad or discard a valid first entry when the confirmation needs correction.
        fun submit() {
            if (active !== dialog || !dialog.isShowing || verifier.enabled != replacing) return
            val value = first.text.toString()
            if (setup) {
                if (!kioskPin.matches(value)) {
                    ui.pinBox.error = activity.getString(R.string.pin_length)
                    first.requestFocus()
                    return
                }
                if (value != second.text.toString()) {
                    second.text?.clear()
                    ui.confirmBox.error = activity.getString(R.string.pin_mismatch)
                    second.requestFocus()
                    return
                }
            } else if (!runCatching { verifier.check(value, now()) }.getOrDefault(false)) {
                first.text?.clear()
                if (waiting()) dismiss() else ui.pinBox.error = activity.getString(R.string.pin_bad)
                return
            }
            dismiss()
            if (setup) recovery(value, replacing, success) else success?.invoke()
        }
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { submit() }
        for (field in listOf(first, second)) {
            field.setOnEditorActionListener { _, action, event ->
                if (action != EditorInfo.IME_ACTION_NEXT && action != EditorInfo.IME_ACTION_DONE &&
                    event?.keyCode != KeyEvent.KEYCODE_ENTER) return@setOnEditorActionListener false
                if (event == null || event.action == KeyEvent.ACTION_UP) {
                    if (setup && field === first) second.requestFocus() else submit()
                }
                true
            }
        }
    }

    private fun recovery(value: String, replacing: Boolean, afterSave: (() -> Unit)?) {
        val random = SecureRandom()
        val code = (1..16).joinToString("") { random.nextInt(10).toString() }
        val dialog = MaterialAlertDialogBuilder(activity).setTitle(R.string.pin_title)
            .setMessage(activity.getString(R.string.pin_recovery, code.chunked(4).joinToString(" ")))
            .setNegativeButton(R.string.go_back, null)
            .setPositiveButton(R.string.pin_saved, null).create()
        show(dialog)
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            if (active !== dialog || !dialog.isShowing || replacing != verifier.enabled) return@setOnClickListener
            if (!runCatching { verifier.set(value, code) }.getOrDefault(false)) {
                activity.note(R.string.pin_unavailable)
                return@setOnClickListener
            }
            dismiss()
            activity.note(R.string.pin_active)
            afterSave?.invoke()
        }
    }
}
