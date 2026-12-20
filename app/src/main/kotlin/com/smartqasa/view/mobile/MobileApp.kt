package com.smartqasa.view.mobile

import android.content.Context
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.edit
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.smartqasa.view.Configuration
import com.smartqasa.view.R
import com.smartqasa.view.connection.Session
import com.smartqasa.view.connection.Wire
import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject

/** Foreground only. New sessions cancel the old subscription and pending updates. */
internal class MobileApp(
    private val activity: AppCompatActivity,
    private val execute: (Command) -> Outcome,
) {
    private val device = ManagedDevice(activity)
    private val prefs = activity.getSharedPreferences("maintenance", Context.MODE_PRIVATE)
    private val gate = Gate(prefs)
    private var subscription: Job? = null
    private var updates: Job? = null
    private var connected = false

    fun start(session: Session) {
        stop()
        val saved = session.config
        if (saved.webhook == null || saved.credential.isNullOrEmpty()) return
        if (saved.reports) updates = activity.lifecycleScope.launch(Dispatchers.IO) {
            val reporting = currentCoroutineContext().job
            var previous: Status? = null
            var next = 0L
            val diagnostics = Diagnostics { type, data ->
                check(reporting.isActive)
                session.api.webhook(session.hook(), type, data)
            }
            while (isActive) {
                val sample = Status.read(activity, saved.display.kiosk)
                val now = android.os.SystemClock.elapsedRealtime()
                if (sample != previous || now >= next) {
                    try {
                        diagnostics.report(sample)
                        previous = sample
                        next = now + 300_000
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        previous = null
                    }
                }
                delay(if (previous == null) 30_000 else 15_000)
            }
        }
        if (saved.commands && !session.site.usesHttp) subscription = activity.lifecycleScope.launch {
            while (isActive) {
                try {
                    val hook = withContext(Dispatchers.IO) { session.hook() }
                    session.connected { wire -> listen(wire, hook) }
                } catch (e: CancellationException) {
                    if (!currentCoroutineContext().isActive) throw e
                } catch (_: Exception) {
                    // Retry while visible. Never log notification payloads, tokens or webhook URLs.
                } finally {
                    connected = false
                }
                delay(20_000)
            }
        }
    }

    private suspend fun listen(wire: Wire, hook: String) {
        val push = PushChannel(wire, hook)
        withTimeout(10_000) { push.subscribe() }
        connected = true
        while (currentCoroutineContext().isActive) {
            val event = push.nextConfirmed()
            val request = withContext(Dispatchers.IO) { gate.accept(event, Instant.now().epochSecond) } ?: continue
            if (!activity.hasWindowFocus() || !connected) {
                remember(request.command, Outcome.BUSY)
                continue
            }
            val status = runCatching { execute(request.command) }.getOrDefault(Outcome.FAILED)
            remember(request.command, status)
        }
    }

    private fun remember(command: Command, result: Outcome) {
        val message = command.name.lowercase().replace('_', ' ') + " · " + result.name.lowercase()
        prefs.edit { putString("outcome", message) }
    }

    fun settings(saved: Configuration, toggle: (Boolean) -> Unit) {
        val supported = saved.webhook != null && !saved.credential.isNullOrEmpty() &&
            (!saved.dashboard.usesHttp || saved.remote != null)
        val message = buildList {
            add(activity.getString(when {
                !supported -> R.string.maintenance_secure
                !saved.commands -> R.string.maintenance_off
                connected -> R.string.maintenance_ready
                else -> R.string.maintenance_wait
            }))
            if (!device.canReboot()) add(activity.getString(R.string.reboot_no))
            prefs.getString("outcome", null)?.let { add(activity.getString(R.string.last_command, it)) }
        }.joinToString("\n\n")
        val dialog = MaterialAlertDialogBuilder(activity).setTitle(R.string.maintenance)
            .setMessage(message).setNegativeButton(R.string.close, null)
        if (saved.commands) {
            dialog.setPositiveButton(R.string.maintenance_disable) { _, _ -> toggle(false) }
        } else if (supported) {
            dialog.setPositiveButton(R.string.maintenance_enable) { _, _ ->
                MaterialAlertDialogBuilder(activity).setTitle(R.string.maintenance_title)
                    .setMessage(R.string.maintenance_consent).setNegativeButton(R.string.go_back, null)
                    .setPositiveButton(R.string.maintenance_enable) { _, _ -> toggle(true) }.show()
            }
        }
        dialog.show()
    }

    fun stop() {
        connected = false
        subscription?.cancel()
        subscription = null
        updates?.cancel()
        updates = null
    }
}
