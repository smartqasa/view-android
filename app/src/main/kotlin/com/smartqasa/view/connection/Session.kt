package com.smartqasa.view.connection

import android.content.Context
import com.smartqasa.view.Configuration
import com.smartqasa.view.browser.Problem
import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.discovery.canReachLocalHomes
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
internal class Session(context: Context, val config: Configuration, val site: Dashboard,
    private val push: Boolean = false) {
    private val app = context.applicationContext
    val api = HomeAssistant(site)
    fun checkRoute() {
        val network = app.currentNetwork()
        val expected = if (push) config.controlRoute(network) else config.route(network)
        if (expected?.origin != site.origin) throw ConnectionFailure(Problem.NETWORK)
        if (site.local && !app.canReachLocalHomes()) throw ConnectionFailure(Problem.PERMISSION)
    }

    fun hook(): String {
        checkRoute()
        return Vault.open(checkNotNull(config.webhook), "hook:" + config.dashboard.origin, config.remote)
    }

    suspend fun <T> connected(block: suspend (Wire) -> T): T {
        val token = withContext(Dispatchers.IO) {
            val secret = Vault.open(checkNotNull(config.credential), config.dashboard.origin, config.remote)
            checkRoute()
            api.refresh(secret).getString("access_token")
        }
        checkRoute()
        return Wire(this).use { wire ->
            withTimeout(15_000) {
                check(wire.read().getString("type") == "auth_required")
                wire.send(JSONObject().put("type", "auth").put("access_token", token))
                if (wire.read().getString("type") != "auth_ok") throw ConnectionFailure(Problem.SESSION)
            }
            block(wire)
        }
    }
}

internal interface ChannelIO : Closeable {
    fun send(message: JSONObject)
    suspend fun read(): JSONObject
    fun audio(data: ByteArray)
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
    override fun audio(data: ByteArray) {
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
