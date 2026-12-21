package com.smartqasa.view.kiosk

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.text.InputFilter
import android.text.InputType
import android.util.Base64
import android.view.View
import android.view.WindowManager
import android.widget.EditText
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.smartqasa.view.R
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
    private fun prompt(message: String, size: Int, submit: (String) -> Unit) {
        val input = EditText(activity).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
            isSaveEnabled = false
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            filters = arrayOf(InputFilter.LengthFilter(size))
            setSingleLine()
            hint = activity.getString(R.string.pin_title)
            filterTouchesWhenObscured = true
        }
        val dialog = MaterialAlertDialogBuilder(activity).setTitle(R.string.pin_title)
            .setMessage(message).setView(input).setNegativeButton(R.string.go_back, null)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val value = input.text.toString()
                input.text.clear()
                submit(value)
            }.create()
        dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        input.requestFocus()
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
        dialog.show()
        dialog.inControls(activity)
    }

    fun authorize(then: () -> Unit) {
        if (!verifier.enabled) return then()
        fun now() = System.currentTimeMillis() / 1000
        val wait = verifier.waiting(now())
        if (wait > 0) {
            android.widget.Toast.makeText(activity, activity.resources.getQuantityString(R.plurals.pin_wait, wait.toInt(), wait),
                android.widget.Toast.LENGTH_LONG).show()
            return
        }
        prompt(activity.getString(R.string.pin_ask), 16) {
            val accepted = runCatching { verifier.check(it, now()) }.getOrDefault(false)
            if (accepted) then() else activity.note(R.string.pin_bad)
        }
    }

    fun enroll() {
        prompt(activity.getString(R.string.pin_setup), 10) { first ->
            if (!kioskPin.matches(first)) return@prompt activity.note(R.string.pin_length)
            prompt(activity.getString(R.string.pin_confirm), 10) { next ->
                if (first != next) activity.note(R.string.pin_mismatch)
                else {
                    val random = SecureRandom()
                    val code = (1..16).joinToString("") { random.nextInt(10).toString() }
                    val dialog = MaterialAlertDialogBuilder(activity).setTitle(R.string.pin_title)
                        .setMessage(activity.getString(R.string.pin_recovery, code.chunked(4).joinToString(" ")))
                        .setNegativeButton(R.string.go_back, null)
                        .setPositiveButton(R.string.pin_saved) { _, _ ->
                            val saved = runCatching { verifier.set(first, code) }.getOrDefault(false)
                            activity.note(if (saved) R.string.pin_active else R.string.not_supported)
                        }.create()
                    dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                    dialog.show()
                    dialog.inControls(activity)
                }
            }
        }
    }
}
