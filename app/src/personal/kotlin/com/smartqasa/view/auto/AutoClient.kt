package com.smartqasa.view.auto

import android.content.Context
import com.smartqasa.view.AppLock
import com.smartqasa.view.Configuration
import com.smartqasa.view.SettingsStore
import com.smartqasa.view.connection.DeviceIdentity
import com.smartqasa.view.connection.HomeRoutes
import com.smartqasa.view.connection.Session
import com.smartqasa.view.connection.ViewFailure
import com.smartqasa.view.connection.ViewProtocol
import com.smartqasa.view.connection.viewResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

internal class AutoFailure(override val message: String) : Exception(message)

private const val CHANGED = "Your home or connection changed. Refresh the controls."
private const val UNCERTAIN = "Action unconfirmed. Check the state before trying again."

/** Use a separate, single-use proof. Never disturb alert delivery or create a registration. */
internal suspend fun ViewProtocol.carRequest(tap: JSONObject? = null): JSONObject {
    if (subscription != 0 || !supportsAndroidAuto) throw AutoFailure("Update SmartQasa View in Home Assistant.")
    val id = if (tap == null) send("auto_get") else send("auto_tap", tap)
    val reply = wire.read()
    if (reply.opt("id") == id && reply.opt("type") == "result" && reply.opt("success") == false) {
        throw AutoFailure(when (reply.optJSONObject("error")?.optString("code")) {
            "conflict" -> "Layout or state changed. Refresh the controls."
            "not_authorized", "unauthorized" -> "Check this phone’s access in Home Assistant."
            "unavailable" -> "Control unavailable. Check Home Assistant."
            "confirmation_required" -> "Refresh and confirm this action."
            else -> if (tap == null) "Could not load controls." else UNCERTAIN
        })
    }
    return reply.viewResult(id)
}

internal class AutoClient(context: Context) {
    private val app = context.applicationContext
    private val routes = HomeRoutes(app, backgroundLocation = true)
    private val store = SettingsStore(app)
    private val mutex = Mutex()
    private data class Snapshot(val home: Configuration, val layout: AutoLayout, val consumed: Boolean = false)
    @Volatile private var snapshot: Snapshot? = null

    private fun permitted(home: Configuration) = home.deliveryEnabled && AppLock.carAllowed(app, home) &&
        store.read()?.sameDelivery(home) == true

    fun canDisplay(): Boolean = snapshot?.let { permitted(it.home) } == true

    suspend fun load(): AutoLayout = mutex.withLock {
        val home = store.read()?.takeIf { it.registered && !it.display.kiosk }
            ?: throw AutoFailure("Register personal View on your phone when parked.")
        val layout = try {
            readAutoLayout(request(home, null))
        } catch (e: CancellationException) {
            throw e
        } catch (e: AutoFailure) {
            throw e
        } catch (_: Exception) {
            throw AutoFailure("Check the Android Auto layout in SmartQasa View.")
        }
        if (!permitted(home)) throw AutoFailure(CHANGED)
        snapshot = Snapshot(home, layout)
        layout
    }

    suspend fun tap(layout: AutoLayout, tab: Int, item: Int, confirmed: Boolean) = mutex.withLock {
        val current = snapshot ?: throw AutoFailure(CHANGED)
        if (current.consumed || current.layout !== layout || !permitted(current.home)) throw AutoFailure(CHANGED)
        val fields = layout.tapFields(tab, item, confirmed)
        // Consume even on a timeout. A response may have been lost after the action ran.
        snapshot = current.copy(consumed = true)
        request(current.home, fields)
        Unit
    }

    private suspend fun request(home: Configuration, fields: JSONObject?): JSONObject {
        if (!AppLock.carAllowed(app, home))
            throw AutoFailure("When parked, allow Android Auto in View’s App lock settings.")
        if (!home.deliveryEnabled) throw AutoFailure("Check connection security in View when parked.")
        val network = routes.activeNetwork ?: throw AutoFailure("No network connection.")
        val site = routes.resolve(home, push = true) ?: throw AutoFailure("No approved connection to your home.")
        val failed = if (fields == null) "Could not reach your home." else UNCERTAIN
        return try {
            withTimeoutOrNull(15_000L) {
                val scope = currentCoroutineContext()
                fun check() {
                    scope.ensureActive()
                    if (!permitted(home) || routes.activeNetwork != network) throw AutoFailure(CHANGED)
                    routes.check(home, site, push = true)
                }
                check()
                val key = withContext(Dispatchers.IO) {
                    DeviceIdentity.load(app, home.dashboard.origin, requireNotNull(home.installId))
                }
                check()
                Session.guarded(home, site, ::check).connected { wire ->
                    val protocol = ViewProtocol(wire)
                    protocol.open(key, subscribe = false)
                    check()
                    protocol.carRequest(fields).also { check() }
                }
            } ?: throw AutoFailure(failed)
        } catch (e: CancellationException) {
            throw e
        } catch (e: AutoFailure) {
            throw e
        } catch (_: ViewFailure) {
            throw AutoFailure(if (fields == null) "Check the phone’s View registration when parked." else UNCERTAIN)
        } catch (_: Exception) {
            throw AutoFailure(failed)
        }
    }
}
