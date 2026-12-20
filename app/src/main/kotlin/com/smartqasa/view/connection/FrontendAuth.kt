package com.smartqasa.view.connection

import android.webkit.WebView
import androidx.webkit.WebMessageCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.smartqasa.view.Configuration
import com.smartqasa.view.browser.Problem
import com.smartqasa.view.core.Dashboard
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** Reply to the requesting document only. No secret is interpolated into executable JavaScript. */
object FrontendAuth {
    private const val BRIDGE = "externalAppV2"

    private val script = """
        if (window === window.top) {
          const bridge = window.externalAppV2;
          bridge.onmessage = event => {
            const result = JSON.parse(event.data);
            if (result.bus) window.externalBus(result.bus);
            else if (result.revoke) window.externalAuthRevokeToken(result.ok);
            else window.externalAuthSetToken(result.ok, result.token);
          };
          // Older frontends call methods instead of posting a V2 envelope.
          window.externalApp = {
            externalBus(data) {
              bridge.postMessage(JSON.stringify({type:"externalBus", payload:JSON.parse(data)}));
            },
            getExternalAuth(data) {
              bridge.postMessage(JSON.stringify({type:"getExternalAuth", payload:JSON.parse(data)}));
            },
            revokeExternalAuth(data) {
              bridge.postMessage(JSON.stringify({type:"revokeExternalAuth", payload:JSON.parse(data)}));
            }
          };
        }
    """.trimIndent()

    internal sealed interface Request {
        data object Refresh : Request
        data object Revoke : Request

        // HA waits for this result before requesting a token. No optional native actions are exposed.
        data class Capabilities(val id: Int) : Request {
            fun reply(): String = JSONObject().put("bus", JSONObject()
                .put("id", id).put("type", "result").put("success", true)
                .put("result", JSONObject())).toString()
        }
    }

    internal fun request(data: String): Request? {
        if (data.length > 2048) return null
        return runCatching {
            val envelope = JSONObject(data)
            val payload = envelope.getJSONObject("payload")
            when (envelope.getString("type")) {
                "externalBus" -> {
                    if (payload.optString("type") != "config/get") return null
                    val id = payload.opt("id") as? Int ?: return null
                    if (id > 0) Request.Capabilities(id) else null
                }
                "getExternalAuth" -> Request.Refresh.takeIf { payload.optString("callback") == "externalAuthSetToken" }
                "revokeExternalAuth" -> Request.Revoke.takeIf { payload.optString("callback") == "externalAuthRevokeToken" }
                else -> null
            }
        }.getOrNull()
    }

    fun install(
        view: WebView, scope: CoroutineScope, config: Configuration, site: Dashboard,
        current: () -> Boolean, problem: (Problem) -> Unit, signedOut: () -> Unit,
    ) {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER) ||
            !WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            problem(Problem.WEBVIEW)
            return
        }
        val app = view.context.applicationContext
        val allowed = setOf(site.origin)
        var busy = false
        WebViewCompat.addWebMessageListener(view, BRIDGE, allowed) { _, message, source, main, reply ->
            if (!main || !current() || message.type != WebMessageCompat.TYPE_STRING ||
                Dashboard.parse(source.toString())?.origin != site.origin) return@addWebMessageListener
            val request = request(message.data.orEmpty()) ?: return@addWebMessageListener
            if (request is Request.Capabilities) {
                reply.postMessage(request.reply())
                return@addWebMessageListener
            }
            if (busy) return@addWebMessageListener
            val revoke = request == Request.Revoke
            busy = true
            scope.launch {
                val result = runCatching {
                    withContext(Dispatchers.IO) {
                        val secret = Vault.open(checkNotNull(config.credential), config.dashboard.origin, config.remote)
                        if (config.route(app.currentNetwork())?.origin != site.origin)
                            throw ConnectionFailure(Problem.NETWORK)
                        val api = HomeAssistant(site)
                        if (revoke) {
                            api.revoke(secret)
                            null
                        } else api.refresh(secret)
                    }
                }
                busy = false
                if (!current()) return@launch
                val response = JSONObject().put("revoke", revoke).put("ok", result.isSuccess)
                    .put("token", result.getOrNull())
                reply.postMessage(response.toString())
                when {
                    result.isFailure -> problem(checkNotNull(result.exceptionOrNull()).asProblem())
                    revoke -> signedOut()
                }
            }
        }
        WebViewCompat.addDocumentStartJavaScript(view, script, allowed)
    }
}
