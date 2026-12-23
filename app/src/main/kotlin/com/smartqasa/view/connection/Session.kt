package com.smartqasa.view.connection

import com.smartqasa.view.Configuration
import com.smartqasa.view.browser.Problem
import com.smartqasa.view.core.Dashboard
import java.io.Closeable
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString.Companion.toByteString
import org.json.JSONObject

/** Each operation stays on the same approved origin even when the active network changes. */
internal class Session private constructor(val config: Configuration, val site: Dashboard, private val guard: () -> Unit) {
    constructor(routes: HomeRoutes, config: Configuration, site: Dashboard, push: Boolean = false) :
        this(config, site, { routes.check(config, site, push) })

    companion object {
        fun guarded(config: Configuration, site: Dashboard, guard: () -> Unit) = Session(config, site, guard)

        fun forDelivery(routes: HomeRoutes, config: Configuration, site: Dashboard,
            legacyServer: Boolean = false, guard: () -> Unit) =
            Session(config, site) {
                guard()
                if (config.manageApps && !site.usesHttp) routes.checkSecureControl(config, site, legacyServer)
                else routes.check(config, site, push = !config.foregroundTextOnly)
            }

        /** Ask the selected HTTPS server, never a superseded address or a proposed internal URL. */
        fun forLookup(routes: HomeRoutes, config: Configuration): Session {
            val site = config.remote?.let { requireNotNull(Dashboard.forSetup(it)) } ?: config.dashboard
            return Session(config, site) { routes.checkLookup(config, site) }
        }
    }

    val api = HomeAssistant(site, ::checkRoute)
    fun checkRoute() = guard()

    suspend fun <T> connected(access: String? = null, block: suspend (Wire) -> T): T =
        authenticatedWire(access).use { block(it) }

    /** The caller owns this connection and must close it when the operation ends. */
    suspend fun authenticatedWire(access: String? = null): Wire {
        val token = access ?: withContext(Dispatchers.IO) {
            val secret = config.openCredential()
            checkRoute()
            api.refresh(secret).getString("access_token")
        }
        checkRoute()
        val wire = Wire(this)
        try {
            withTimeout(15_000) {
                check(wire.read().getString("type") == "auth_required")
                wire.send(JSONObject().put("type", "auth").put("access_token", token))
                if (wire.read().getString("type") != "auth_ok") throw ConnectionFailure(Problem.SESSION)
            }
            return wire
        } catch (failure: Throwable) {
            wire.close()
            throw failure
        }
    }
}

internal interface ChannelIO : Closeable {
    fun send(message: JSONObject)
    suspend fun read(): JSONObject
    fun binary(data: ByteArray)
}

internal class Wire(private val session: Session) : WebSocketListener(), ChannelIO {
    private val events = Channel<String>(64)
    private val socket = client.newWebSocket(
        Request.Builder().url(session.site.origin + "/api/websocket").build(), this)

    override fun onMessage(webSocket: WebSocket, text: String) {
        if (text.length > 512_000 || !events.trySend(text).isSuccess) close()
    }

    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
        events.close(IOException("Connection lost"))
    }

    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) = close()

    override suspend fun read(): JSONObject {
        val value = events.receive()
        session.checkRoute()
        return JSONObject(value)
    }
    override fun send(message: JSONObject) {
        session.checkRoute()
        check(socket.send(message.toString()))
    }
    override fun binary(data: ByteArray) {
        session.checkRoute()
        check(socket.send(data.toByteString()))
    }

    override fun close() {
        events.close()
        socket.cancel()
    }

    companion object {
        val client = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
            .pingInterval(30, TimeUnit.SECONDS).retryOnConnectionFailure(false).build()
    }
}
