package com.smartqasa.view

import android.app.Activity
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import android.os.PowerManager
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.annotation.RequiresApi
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.withResumed
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.smartqasa.view.kiosk.DeviceSettings
import com.smartqasa.view.kiosk.inControls
import kotlinx.coroutines.launch

/** A one-use handoff between the locked screen and the recreated MainActivity.
 * Nothing in an Intent, saved state or on disk can grant access. */
internal class UnlockHandoff : ViewModel() {
    private var grant: Long? = null
    var shortcut: Intent? = null
    fun issue(now: Long) { grant = now }
    fun consume(now: Long): Boolean {
        val issued = grant ?: return false
        grant = null
        return now - issued in 0..5_000L
    }
    fun clear() { grant = null }
}

internal class AppLock(private val host: MainActivity) {
    private val handoff by host.viewModels<UnlockHandoff>()
    private val prefs by lazy { host.getSharedPreferences("app_lock", Context.MODE_PRIVATE) }
    private val keyguard by lazy { host.getSystemService(KeyguardManager::class.java) }
    private val power by lazy { host.getSystemService(PowerManager::class.java) }
    val enabled get() = prefs.getBoolean("enabled", false)
    val minutes get() = prefs.getInt("minutes", 0).takeIf { it in delays } ?: 0
    private var away: Long? = null
    private var screenOff = false
    private var observing = false
    private var prompt: CancellationSignal? = null
    private var verify: (() -> Unit)? = null
    private var locked = false
    private var attempted = false
    var waitingForChange = false
        private set
    private val credentials = host.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        finishPrompt(it.resultCode == Activity.RESULT_OK)
    }
    private val screen = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != Intent.ACTION_SCREEN_OFF || !enabled) return
            screenOff = true
            handoff.clear()
            waitingForChange = false
            cancel()
            if (!locked) {
                conceal()
                if (host.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) host.recreate()
            }
        }
    }

    private fun secure() {
        host.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        if (!observing) {
            ContextCompat.registerReceiver(host, screen, android.content.IntentFilter(Intent.ACTION_SCREEN_OFF),
                ContextCompat.RECEIVER_NOT_EXPORTED)
            observing = true
        }
    }

    fun onCreate(firstLaunch: Boolean): Boolean {
        if (!enabled) return false
        secure()
        if (handoff.consume(SystemClock.elapsedRealtime()) && !keyguard.isDeviceLocked && power.isInteractive) return false
        if (firstLaunch) remember(host.intent)
        locked = true
        // This window is created before any home, WebView, Assist, or setup controls exist.
        val panel = LinearLayout(host).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(host.getColor(R.color.canvas))
            val pad = (24 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad, pad, pad)
        }
        fun label(res: Int, size: Float) = TextView(host).apply {
            setText(res)
            textSize = size
            gravity = Gravity.CENTER
            setTextColor(host.getColor(R.color.ink))
            setPadding(0, 0, 0, (16 * resources.displayMetrics.density).toInt())
        }
        panel.addView(label(R.string.app_lock_locked, 26f))
        panel.addView(label(if (Build.VERSION.SDK_INT >= 30) R.string.app_lock_bio else R.string.app_lock_credential, 16f))
        panel.addView(Button(host).apply {
            id = R.id.unlockView
            setText(R.string.app_lock_unlock)
            setOnClickListener { unlock() }
        })
        host.setContentView(panel)
        return true
    }

    fun remember(intent: Intent) { handoff.shortcut = intent }
    fun takeShortcut(): Intent? = handoff.shortcut.also { handoff.shortcut = null }

    fun onResume() {
        if (!locked || attempted) return
        host.window.decorView.post {
            if (available() && !attempted && !keyguard.isDeviceLocked) unlock()
        }
    }

    private fun unlock() {
        attempted = true
        authenticate(R.string.app_lock_unlock) {
            handoff.issue(SystemClock.elapsedRealtime())
            host.recreate()
        }
    }

    private fun conceal() {
        host.findViewById<View>(android.R.id.content)?.visibility = View.INVISIBLE
    }

    fun onStop() {
        if (!enabled) return
        away = SystemClock.elapsedRealtime()
        conceal()
        if (keyguard.isDeviceLocked || !power.isInteractive) screenOff = true
        // The system credential screen can stop this activity. Keep the old UI
        // hidden until the result arrives, even during the grace period.
        waitingForChange = verify != null && !screenOff
    }

    fun onReturn(): Boolean {
        val left = away ?: return false
        away = null
        if (waitingForChange) return true
        if (enabled && expired(left, SystemClock.elapsedRealtime(), minutes, screenOff ||
                keyguard.isDeviceLocked || !power.isInteractive)) return true
        host.findViewById<View>(android.R.id.content)?.visibility = View.VISIBLE
        return false
    }

    fun onDestroy() {
        cancel()
        if (observing) host.unregisterReceiver(screen)
    }

    fun lockNow() {
        if (!enabled) return
        handoff.clear()
        conceal()
        host.recreate()
    }

    fun change(on: Boolean, delay: Int, refresh: () -> Unit) {
        if (delay !in delays) return
        authenticate(R.string.app_lock_verify) {
            val change = prefs.edit().putBoolean("enabled", on).putInt("minutes", delay)
            if (!on || !enabled) change.remove("auto_install")
            if (!change.commit()) {
                toast(R.string.app_lock_error)
                return@authenticate
            }
            if (on) secure() else {
                handoff.clear()
                host.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
            }
            refresh()
        }
    }

    fun allowCar(home: Configuration, allow: Boolean, refresh: () -> Unit) {
        if (!enabled || !home.registered) return
        authenticate(R.string.app_lock_verify) {
            if (!enabled || SettingsStore(host).read()?.sameDelivery(home) != true) return@authenticate
            prefs.edit().putString("auto_install", if (allow) home.installId else null).apply()
            refresh()
        }
    }

    private fun toast(message: Int) = Toast.makeText(host, message, Toast.LENGTH_LONG).show()
    private fun available() = !host.isFinishing && !host.isDestroyed &&
        host.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
    private fun cancel() {
        verify = null
        prompt?.cancel()
        prompt = null
    }
    private fun finishPrompt(success: Boolean) {
        val result = verify ?: return
        prompt = null
        host.lifecycleScope.launch {
            host.lifecycle.withResumed {
                if (result !== verify) return@withResumed
                verify = null
                val accepted = success && available() && !keyguard.isDeviceLocked &&
                    power.isInteractive && keyguard.isDeviceSecure
                if (accepted) result()
                if (waitingForChange) {
                    waitingForChange = false
                    if (accepted && enabled) handoff.issue(SystemClock.elapsedRealtime())
                    host.recreate()
                }
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun authenticate(title: Int, success: () -> Unit) {
        if (verify != null || !available()) return
        if (!keyguard.isDeviceSecure) {
            toast(R.string.app_lock_missing)
            return
        }
        verify = success
        try {
            if (Build.VERSION.SDK_INT >= 30) biometric(title)
            else credentials.launch(requireNotNull(keyguard.createConfirmDeviceCredentialIntent(host.getString(title), null)))
        } catch (_: RuntimeException) {
            cancel()
            toast(R.string.app_lock_unavailable)
        }
    }

    @RequiresApi(30)
    private fun biometric(title: Int) {
        val signal = CancellationSignal()
        prompt = signal
        BiometricPrompt.Builder(host).setTitle(host.getString(title))
            .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG or
                BiometricManager.Authenticators.DEVICE_CREDENTIAL)
            .build().authenticate(signal, host.mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    if (prompt === signal) finishPrompt(true)
                }
                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    if (prompt !== signal) return
                    finishPrompt(false)
                    if (errorCode != BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED &&
                        errorCode != BiometricPrompt.BIOMETRIC_ERROR_CANCELED) toast(R.string.app_lock_unavailable)
                }
            })
    }

    companion object {
        fun carAllowed(context: Context, home: Configuration): Boolean {
            if (!home.registered || home.display.kiosk) return false
            val prefs = context.getSharedPreferences("app_lock", Context.MODE_PRIVATE)
            return !prefs.getBoolean("enabled", false) || prefs.getString("auto_install", null) == home.installId
        }

        val delays = listOf(0, 1, 5, 15)
        fun expired(left: Long, now: Long, minutes: Int, screenOff: Boolean): Boolean =
            screenOff || minutes !in delays || now < left || now - left >= minutes * 60_000L
    }
}

internal fun DeviceSettings.personalSecurityRows(activity: AppCompatActivity, saved: Configuration) {
    if (saved.display.kiosk || activity !is MainActivity) return
    val guard = activity.appLock
    category(R.string.app_lock, R.string.app_lock_summary, R.drawable.ic_lock, R.id.appLock) {
        val on = guard.enabled
        fun change(enable: Boolean, delay: Int) {
            guard.change(enable, delay) { if (isShowing) refresh() }
        }
        toggleRow(R.string.app_lock_enable, on, R.id.enableAppLock, R.string.app_lock_description) {
            change(!on, guard.minutes)
        }
        if (!on) return@category
        val values = AppLock.delays.map {
            when (it) {
                0 -> activity.getString(R.string.app_lock_immediate)
                1 -> activity.getString(R.string.app_lock_after_one)
                else -> activity.getString(R.string.app_lock_after_minutes, it)
            }
        }.toTypedArray()
        val selected = AppLock.delays.indexOf(guard.minutes)
        row(R.string.app_lock_delay, values[selected], detail = R.string.app_lock_screen) {
            MaterialAlertDialogBuilder(activity).setTitle(R.string.app_lock_delay)
                .setSingleChoiceItems(values, selected) { dialog, which ->
                    dialog.dismiss()
                    if (which != selected) change(true, AppLock.delays[which])
                }.setNegativeButton(android.R.string.cancel, null).show().inControls(activity)
        }
        if (saved.registered) {
            val carAllowed = AppLock.carAllowed(activity, saved)
            toggleRow(R.string.app_lock_car, carAllowed, detail = R.string.app_lock_car_detail) {
                guard.allowCar(saved, !carAllowed) { if (isShowing) refresh() }
            }
        }
        row(R.string.app_lock_now) { dismiss(); guard.lockNow() }
    }
}
