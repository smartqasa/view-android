package com.smartqasa.view.mobile

import android.app.KeyguardManager
import android.content.Context
import androidx.lifecycle.Lifecycle
import com.smartqasa.view.Configuration
import com.smartqasa.view.MainActivity
import com.smartqasa.view.SettingsStore
import com.smartqasa.view.browser.Problem
import com.smartqasa.view.connection.ConnectionFailure
import com.smartqasa.view.connection.DeviceIdentity
import com.smartqasa.view.connection.Session
import com.smartqasa.view.connection.ViewError
import com.smartqasa.view.connection.ViewFailure
import com.smartqasa.view.connection.ViewProtocol
import com.smartqasa.view.connection.viewResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.net.SocketTimeoutException

internal enum class ConnectionTestResult {
    SUCCESS, NO_NETWORK, NO_ROUTE, SIGN_IN, REGISTRATION, TIMEOUT, FAILED, CHANGED
}

internal fun connectionResult(error: Exception): ConnectionTestResult = when (error) {
    is ConnectionFailure -> when (error.problem) {
        Problem.SESSION, Problem.ACCOUNT -> ConnectionTestResult.SIGN_IN
        Problem.NETWORK, Problem.PERMISSION, Problem.NOT_HOME, Problem.LOCAL_ADDRESS -> ConnectionTestResult.NO_ROUTE
        Problem.OFFLINE -> ConnectionTestResult.NO_NETWORK
        else -> ConnectionTestResult.FAILED
    }
    is ViewFailure -> when (error.reason) {
        ViewError.MISSING, ViewError.AUTHORIZATION, ViewError.REVOKED -> ConnectionTestResult.REGISTRATION
        else -> ConnectionTestResult.FAILED
    }
    is SocketTimeoutException -> ConnectionTestResult.TIMEOUT
    is Changed -> ConnectionTestResult.CHANGED
    is CancellationException -> throw error
    else -> ConnectionTestResult.FAILED
}

private class Changed : Exception()

// Independent one-shot registration proof. Do not replace the delivery subscription,
// enroll a new device, revoke an existing registration or send a status snapshot.
private suspend fun foregroundSession(context: Context, home: Configuration, control: Boolean,
    action: suspend (ViewProtocol) -> Unit): ConnectionTestResult {
    val host = context as? MainActivity ?: return ConnectionTestResult.CHANGED
    val id = home.installId?.takeIf { home.registered } ?: return ConnectionTestResult.REGISTRATION
    if (control && !home.deliveryEnabled) return ConnectionTestResult.NO_ROUTE
    val routes = host.routes
    val network = routes.activeNetwork ?: return ConnectionTestResult.NO_NETWORK
    val site = routes.resolve(home, push = control) ?: return ConnectionTestResult.NO_ROUTE
    val store = SettingsStore(context)
    val lock = host.getSystemService(KeyguardManager::class.java)
    fun current() {
        if (!host.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) || host.isFinishing ||
            lock.isDeviceLocked || store.read()?.sameDelivery(home) != true || routes.activeNetwork != network)
            throw Changed()
        routes.check(home, site, push = control)
    }
    return try {
        withTimeoutOrNull(20_000) {
            current()
            val identity = withContext(Dispatchers.IO) { DeviceIdentity.load(context, home.dashboard.origin, id) }
            current()
            Session.guarded(home, site, ::current).connected { wire ->
                val protocol = ViewProtocol(wire)
                protocol.open(identity, subscribe = false)
                current()
                action(protocol)
                current()
            }
            ConnectionTestResult.SUCCESS
        } ?: ConnectionTestResult.TIMEOUT
    } catch (error: Exception) {
        connectionResult(error)
    }
}

internal suspend fun testConnection(context: Context, home: Configuration): ConnectionTestResult =
    foregroundSession(context, home, control = false) {}.also {
        DiagnosticHistory.record(context, home, "test", it.name.lowercase())
    }

internal fun validTagId(value: String): Boolean =
    value.length in 1..256 && value.codePointCount(0, value.length) <= 128 && value == value.trim() &&
        value != "." && value != ".." && value.none { it.isISOControl() || it in "/\\?#%" } &&
        value.toByteArray().toString(Charsets.UTF_8) == value

internal suspend fun submitTag(protocol: ViewProtocol, tagId: String) {
    require(validTagId(tagId))
    check(protocol.subscription == 0 && protocol.supportsNfcTags)
    val id = protocol.send("scan_tag", JSONObject().put("tag_id", tagId))
    protocol.wire.read().viewResult(id)
}

internal suspend fun sendTag(context: Context, home: Configuration, tagId: String): Boolean {
    if (!validTagId(tagId)) return false
    // Never retry an ambiguous delivery. The automation might already have executed.
    return foregroundSession(context, home, control = true) { submitTag(it, tagId) } == ConnectionTestResult.SUCCESS
}
