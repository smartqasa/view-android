package com.smartqasa.view.kiosk

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.location.LocationManagerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.smartqasa.view.Configuration
import com.smartqasa.view.R
import com.smartqasa.view.mobile.AlertOptions
import com.smartqasa.view.mobile.ConnectionMode
import com.smartqasa.view.mobile.ConnectionPolicy
import com.smartqasa.view.mobile.ConnectionTestResult
import com.smartqasa.view.mobile.DiagnosticHistory
import com.smartqasa.view.mobile.LocationSharing
import com.smartqasa.view.mobile.testConnection
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Opened only from the authorized settings drawer. External pickers must not bypass kiosk protection. */
internal class ConnectionSettings(
    private val host: AppCompatActivity,
    private val read: () -> Configuration?,
    private val restricted: () -> Boolean,
    private val permissions: () -> Unit,
    private val policyChanged: (Configuration, ConnectionMode) -> Unit,
) {
    private var pendingExport: Configuration? = null
    private val createLog = host.registerForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        val home = pendingExport
        pendingExport = null
        if (uri == null || uri.scheme != "content" || home == null || !current(home) || restricted()) return@registerForActivityResult
        // The picker may have outlived the drawer. Never use a saved snapshot of the log.
        val text = DiagnosticHistory.export(host, home) ?: return@registerForActivityResult host.note(R.string.diagnostic_none)
        host.lifecycleScope.launch {
            val saved = withContext(Dispatchers.IO) {
                runCatching {
                    checkNotNull(host.contentResolver.openOutputStream(uri, "wt")).use {
                        it.write(text.toByteArray(Charsets.UTF_8))
                    }
                }.isSuccess
            }
            if (current(home)) host.note(if (saved) R.string.diagnostic_saved else R.string.diagnostic_save_error)
        }
    }

    private fun current(home: Configuration) = home.registered && read()?.sameDelivery(home) == true &&
        !host.isFinishing && !host.isDestroyed

    private fun DeviceSettings.active(home: Configuration) = isShowing && current(home) &&
        host.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)

    private fun summary(home: Configuration): String {
        if (!current(home)) return host.getString(R.string.diagnostic_changed)
        val status = ConnectionPolicy.status(host, home)
        val method = when (status.method) {
            "internal" -> "Internal address"
            "link" -> "Home Assistant Link"
            "external" -> "External address"
            else -> null
        }
        val connection = when {
            status.connected -> "Connected · $method"
            !home.deliveryEnabled -> "Dashboard only"
            else -> "No live connection"
        }
        return buildList {
            add(connection)
            if (status.attempts > 0) add("Successful connections · ${status.successes} of ${status.attempts} recent attempts")
            if (status.lastError != "none") add("Last error · " + status.lastError.replace('_', ' '))
        }.joinToString("\n")
    }

    private fun chooseMode(page: DeviceSettings, home: Configuration) {
        val options = listOf(R.string.persistent_auto_detail, R.string.persistent_always_detail,
            R.string.persistent_wifi_detail, R.string.persistent_screen_detail,
            R.string.persistent_never_detail).map { host.getString(it) }.toTypedArray()
        MaterialAlertDialogBuilder(host).setTitle(R.string.persistent_connection)
            .setSingleChoiceItems(options, ConnectionPolicy.read(host, home).ordinal) { dialog, index ->
                dialog.dismiss()
                if (!page.active(home)) return@setSingleChoiceItems
                val mode = ConnectionMode.entries[index]
                if (!ConnectionPolicy.set(host, home, mode)) {
                    host.note(if (home.deliveryEnabled) R.string.persistent_wifi_required else R.string.persistent_local_required)
                    return@setSingleChoiceItems
                }
                policyChanged(home, mode)
                page.refresh()
            }.setNegativeButton(android.R.string.cancel, null).show().inControls(host)
    }

    private fun test(page: DeviceSettings, home: Configuration) {
        var task: Job? = null
        val dialog = MaterialAlertDialogBuilder(host).setTitle(R.string.diagnostic_test)
            .setMessage(R.string.diagnostic_testing).setNegativeButton(R.string.close, null).show()
            .inControls(host) { task?.cancel() }
        task = host.lifecycleScope.launch {
            val result = try {
                testConnection(host, home)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                ConnectionTestResult.FAILED
            }
            if (!dialog.isShowing || !page.isShowing) return@launch
            val text = when (if (current(home)) result else ConnectionTestResult.CHANGED) {
                ConnectionTestResult.SUCCESS -> R.string.diagnostic_success
                ConnectionTestResult.NO_NETWORK -> R.string.diagnostic_network
                ConnectionTestResult.NO_ROUTE -> R.string.diagnostic_route
                ConnectionTestResult.SIGN_IN -> R.string.diagnostic_auth
                ConnectionTestResult.REGISTRATION -> R.string.diagnostic_registration
                ConnectionTestResult.TIMEOUT -> R.string.diagnostic_timeout
                ConnectionTestResult.FAILED -> R.string.diagnostic_failure
                ConnectionTestResult.CHANGED -> R.string.diagnostic_changed
            }
            dialog.setMessage(host.getString(text))
        }
    }

    private fun history(home: Configuration) {
        val time = DateTimeFormatter.ofPattern("MMM d, HH:mm:ss").withZone(ZoneId.systemDefault())
        val results = DiagnosticHistory.entries(host, home).joinToString("\n\n") {
            val category = it.kind.replaceFirstChar { first -> first.uppercaseChar() }
            "${time.format(Instant.ofEpochMilli(it.time))} · $category · ${it.result.replace('_', ' ')}"
        }
        MaterialAlertDialogBuilder(host).setTitle(R.string.diagnostic_history)
            .setMessage(results.ifBlank { host.getString(R.string.diagnostic_none) })
            .setPositiveButton(R.string.close, null).show().inControls(host)
    }

    private fun openSettings(intent: Intent) {
        if (restricted()) return host.note(R.string.stop_first)
        val target = host.packageManager.resolveActivity(intent,
            PackageManager.MATCH_DEFAULT_ONLY or PackageManager.MATCH_SYSTEM_ONLY)?.activityInfo
        if (target == null || !target.exported || !target.enabled) return permissions()
        runCatching { host.startActivity(intent.setClassName(target.packageName, target.name)) }
            .onFailure { permissions() }
    }

    fun rows(page: DeviceSettings, home: Configuration, locations: LocationOptions) = with(page) {
        section(R.string.diagnostic_connection)
        status { summary(home) }
        val mode = ConnectionPolicy.read(host, home)
        val title = when (mode) {
            ConnectionMode.AUTOMATIC -> R.string.persistent_auto
            ConnectionMode.ALWAYS -> R.string.persistent_always
            ConnectionMode.HOME_WIFI -> R.string.persistent_wifi
            ConnectionMode.SCREEN_ON -> R.string.persistent_screen
            ConnectionMode.NEVER -> R.string.persistent_never
        }
        row(R.string.persistent_connection, host.getString(title), R.id.persistentConnection, R.string.persistent_info) {
            if (active(home)) chooseMode(this, home)
        }
        if (home.deliveryEnabled) {
            val remote = ConnectionPolicy.remote(host, home)
            toggleRow(R.string.connection_commands, remote, R.id.connectionCommands, R.string.connection_commands_detail) {
                if (active(home)) {
                    ConnectionPolicy.allowCommands(host, home, !remote)
                    refresh()
                }
            }
        }
        row(R.string.diagnostic_test, id = R.id.testConnection, detail = R.string.diagnostic_test_info) {
            if (active(home)) test(this, home)
        }

        section(R.string.diagnostic_android)
        val precise = host.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val background = LocationSharing.background(host)
        val hasLocation = LocationManagerCompat.isLocationEnabled(host.getSystemService(LocationManager::class.java))
        val access = when {
            !LocationSharing.permitted(host) -> "Location off"
            !precise -> "Approximate location"
            !background -> "Precise while in use"
            else -> "Precise in background"
        }
        val alerts = AlertOptions(host).permitted()
        val power = host.getSystemService(PowerManager::class.java)
        val battery = when {
            ConnectionPolicy.status(host, home).backgroundRestricted -> "Background restricted"
            power.isPowerSaveMode -> "Battery Saver on"
            power.isIgnoringBatteryOptimizations(host.packageName) -> "Exempt"
            else -> "Subject to Android limits"
        }
        row(R.string.diagnostic_notifications, if (alerts) "Allowed" else "Blocked",
            R.id.diagnosticNotifications, if (alerts) 0 else R.string.diagnostic_notice_denied) {
            if (active(home)) openSettings(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, host.packageName))
        }
        row(R.string.diagnostic_app_permissions, access, R.id.diagnosticPermissions,
            if (mode == ConnectionMode.HOME_WIFI && !(precise && background && hasLocation))
                R.string.persistent_wifi_missing else 0) {
            if (active(home)) permissions()
        }
        row(R.string.diagnostic_battery, battery, R.id.diagnosticBattery, R.string.diagnostic_battery_note) {
            if (active(home)) openSettings(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }
        locations.diagnosticLink(this)

        section(R.string.diagnostic_history)
        row(R.string.diagnostic_history, id = R.id.diagnosticHistory, detail = R.string.diagnostic_history_info) {
            if (active(home)) history(home)
        }
        row(R.string.diagnostic_export, id = R.id.saveDiagnostics, detail = R.string.diagnostic_export_detail) {
            if (!active(home)) return@row
            if (restricted()) return@row host.note(R.string.stop_first)
            if (DiagnosticHistory.entries(host, home).isEmpty()) return@row host.note(R.string.diagnostic_none)
            pendingExport = home
            runCatching { createLog.launch("View-diagnostics.txt") }.onFailure {
                pendingExport = null
                host.note(R.string.diagnostic_save_error)
            }
        }
        row(R.string.diagnostic_clear, id = R.id.clearDiagnostics) {
            host.confirm(R.string.diagnostic_clear, R.string.diagnostic_clear_detail, R.string.diagnostic_clear_confirm) {
                if (active(home)) {
                    DiagnosticHistory.clear(host, home)
                    ConnectionPolicy.clearStatistics(host, home)
                    host.note(R.string.diagnostic_cleared)
                    refresh()
                }
            }
        }
    }
}
