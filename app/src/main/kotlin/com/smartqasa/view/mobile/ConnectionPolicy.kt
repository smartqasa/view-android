package com.smartqasa.view.mobile

import android.app.ActivityManager
import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import androidx.core.content.edit
import com.smartqasa.view.Configuration
import com.smartqasa.view.SettingsStore
import com.smartqasa.view.browser.Problem
import com.smartqasa.view.connection.ViewError
import com.smartqasa.view.connection.ViewFailure
import com.smartqasa.view.connection.asProblem
import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.core.HomeNetwork
import java.net.SocketTimeoutException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import org.json.JSONObject

internal enum class ConnectionMode(val persistent: Boolean) {
    AUTOMATIC(false), ALWAYS(true), HOME_WIFI(true), SCREEN_ON(true), NEVER(false)
}

internal data class ConnectionStatus(
    val connected: Boolean, val method: String?, val attempts: Int, val successes: Int,
    val backgroundRestricted: Boolean, val lastError: String,
)

/** Local policy for the shared subscription. Never enables any individual feature or route. */
internal object ConnectionPolicy {
    const val KEY = "connection_diagnostics_v1"
    private const val WINDOW = 20
    private val errors = setOf("offline", "network", "timeout", "server", "certificate", "permission",
        "address", "authentication", "authorization", "registration", "unavailable", "invalid_report", "invalid")
    private fun prefs(context: Context) = context.getSharedPreferences("view_connection", Context.MODE_PRIVATE)
    private fun SharedPreferences.matches(home: Configuration) =
        !home.installId.isNullOrBlank() && getString("id", null) == home.installId &&
            getString("origin", null) == home.dashboard.origin

    fun retain(context: Context, home: Configuration) {
        val options = prefs(context)
        if (!options.matches(home)) {
            options.edit {
                clear()
                if (!home.installId.isNullOrBlank()) {
                    putString("id", home.installId)
                    putString("origin", home.dashboard.origin)
                }
            }
        } else if (!home.deliveryEnabled) options.edit {
            remove("remote")
            if (home.foregroundTextOnly) remove("mode")
        }
    }

    fun read(context: Context, home: Configuration): ConnectionMode {
        val options = prefs(context)
        if (!home.deliveryEnabled || !options.matches(home)) return ConnectionMode.AUTOMATIC
        val value = options.getString("mode", null)
        return ConnectionMode.entries.firstOrNull { it.name == value } ?: ConnectionMode.AUTOMATIC
    }

    private fun hasWifi(home: Configuration) =
        home.network?.startsWith(HomeNetwork.WIFI) == true && HomeNetwork.trusted(home.network)

    fun set(context: Context, home: Configuration, mode: ConnectionMode): Boolean {
        if (!home.registered || mode != ConnectionMode.AUTOMATIC && !home.deliveryEnabled ||
            mode == ConnectionMode.HOME_WIFI && !hasWifi(home)) return false
        retain(context, home)
        prefs(context).edit { putString("mode", mode.name) }
        return true
    }

    fun remote(context: Context, home: Configuration): Boolean {
        val options = prefs(context)
        return home.deliveryEnabled && options.matches(home) && options.getBoolean("remote", false)
    }

    fun allowCommands(context: Context, home: Configuration, enabled: Boolean) {
        if (!home.deliveryEnabled || SettingsStore(context).read()?.sameDelivery(home) != true) return
        retain(context, home)
        prefs(context).edit { putBoolean("remote", enabled) }
    }

    fun companion(context: Context, home: Configuration, data: JSONObject): Outcome {
        val mode = when (data.opt("persistent")) {
            "always" -> ConnectionMode.ALWAYS
            "home_wifi" -> ConnectionMode.HOME_WIFI
            "screen_on" -> ConnectionMode.SCREEN_ON
            "never" -> ConnectionMode.NEVER
            else -> return Outcome.UNSUPPORTED
        }
        val app = context.applicationContext
        fun permittedHome() = SettingsStore(app).read()?.takeIf {
            it.sameDelivery(home) && remote(app, it) && NotificationCommands.allowed(app, it) &&
                (mode != ConnectionMode.HOME_WIFI || hasWifi(it))
        }
        if (permittedHome() == null) return Outcome.DENIED
        // A new route restriction may close the very socket carrying the receipt.
        // Let the caller acknowledge acceptance before changing the subscription.
        val queued = Handler(Looper.getMainLooper()).post {
            val saved = permittedHome() ?: return@post
            if (read(app, saved) != mode && set(app, saved, mode)) AlertService.sync(app, saved)
        }
        return if (queued) Outcome.APPLIED else Outcome.FAILED
    }

    // Foreground delivery is independent. Losing access to the SSID must never
    // turn Home Wi-Fi only into Automatic.
    fun allowed(context: Context, home: Configuration, current: () -> String?): Boolean =
        home.deliveryEnabled && when (read(context, home)) {
            ConnectionMode.NEVER -> false
            ConnectionMode.SCREEN_ON -> context.getSystemService(PowerManager::class.java).isInteractive
            ConnectionMode.HOME_WIFI -> hasWifi(home) && current() == home.network
            else -> true
        }

    fun method(home: Configuration, site: Dashboard) = when {
        site.local || site.origin == home.internalOrigin -> "internal"
        home.cloud && site.origin == (home.remote ?: home.primaryExternal) -> "link"
        else -> "external"
    }

    private fun restricted(context: Context) = Build.VERSION.SDK_INT >= 28 &&
        context.getSystemService(ActivityManager::class.java).isBackgroundRestricted

    fun status(context: Context, home: Configuration): ConnectionStatus {
        val options = prefs(context).takeIf { home.registered && it.matches(home) }
        val attempts = options?.getString("attempts", null).orEmpty().takeLast(WINDOW)
        val active = Delivery.activeMethod(home)
        return ConnectionStatus(active != null, active, attempts.length, attempts.count { it == '1' },
            restricted(context), options?.getString("error", null)?.takeIf { it in errors } ?: "none")
    }

    fun clearStatistics(context: Context, home: Configuration) {
        prefs(context).takeIf { it.matches(home) }?.edit { remove("attempts"); remove("error") }
    }

    /** Error messages can contain addresses, credentials or server responses. Retain only these codes. */
    fun error(cause: Throwable): String = when (cause) {
        is SocketTimeoutException, is TimeoutCancellationException -> "timeout"
        is SecurityException -> "permission"
        is ViewFailure -> when (cause.reason) {
            ViewError.REVOKED, ViewError.MISSING -> "registration"
            ViewError.AUTHORIZATION -> "authorization"
            ViewError.INVALID_REPORT -> "invalid_report"
            ViewError.INVALID -> "invalid"
            ViewError.UNAVAILABLE, ViewError.REPLACED -> "unavailable"
        }
        else -> when (cause.asProblem()) {
            Problem.OFFLINE -> "offline"
            Problem.NETWORK, Problem.PAIR_NETWORK -> "network"
            Problem.CERTIFICATE -> "certificate"
            Problem.PERMISSION -> "permission"
            Problem.ADDRESS, Problem.LOCAL_ADDRESS, Problem.REDIRECT -> "address"
            Problem.SESSION -> "authentication"
            Problem.ACCOUNT -> "authorization"
            Problem.INTEGRATION, Problem.REGISTRATION -> "registration"
            Problem.NOT_HOME -> "invalid"
            else -> "server"
        }
    }

    /** Count completed subscription handshakes once. A dropped socket is an error, not another attempt. */
    fun record(context: Context, home: Configuration, result: String, attempt: Boolean = false) {
        val options = prefs(context)
        if (!home.registered || !options.matches(home)) return
        val success = result == "connected" || result == "reconnected"
        val error = result in errors
        if (!success && !error && result != "disconnected" && result != "connecting") return
        if (attempt || error && options.getString("error", null) != result) options.edit {
            if (attempt) {
                val history = options.getString("attempts", null).orEmpty()
                putString("attempts", (history + if (success) "1" else "0").takeLast(WINDOW))
            }
            if (error) putString("error", result)
        }
        DiagnosticHistory.record(context, home, "connection", result)
    }

    fun attach(context: Context, home: Configuration, site: Dashboard, fields: JSONObject) {
        if (!home.reports) {
            fields.put(KEY, JSONObject.NULL)
            return
        }
        val stats = status(context, home)
        val alerts = AlertOptions(context)
        val enabled = home.deliveryEnabled && alerts.enabled(home, "messages") && alerts.permitted()
        fields.put(KEY, JSONObject().put("method", method(home, site)).put("attempts", stats.attempts)
            .put("successes", stats.successes).put("background_restricted", stats.backgroundRestricted)
            .put("last_error", stats.lastError).put("notifications", enabled))
    }

    suspend fun sample(context: Context, home: Configuration, block: suspend () -> Boolean): Boolean {
        val sent = try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            DiagnosticHistory.record(context, home, "sensor", "failed")
            throw e
        }
        DiagnosticHistory.record(context, home, "sensor", if (sent) "sent" else "rejected")
        return sent
    }
}
