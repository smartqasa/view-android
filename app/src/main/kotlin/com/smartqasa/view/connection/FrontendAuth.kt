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
          // Dash signals only whether its dock already contains an Assist shortcut.
          window.addEventListener("smartqasa-assist-dock", event => {
            if (typeof event.detail === "boolean") {
              bridge.postMessage(JSON.stringify({type:"assistDock", payload:{visible:event.detail}}));
            }
          });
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
        data class AssistDock(val visible: Boolean) : Request
        data class ShowAssist(val pipeline: String?) : Request

        // HA waits for this result before requesting a token.
        data class Capabilities(val id: Int) : Request {
            fun reply(): String = JSONObject().put("bus", JSONObject()
                .put("id", id).put("type", "result").put("success", true)
                .put("result", JSONObject().put("hasAssist", true))).toString()
        }
    }

    private fun bus(message: JSONObject): Request? {
        val id = message.opt("id") as? Int ?: return null
        if (id <= 0) return null
        return when (message.optString("type")) {
            "config/get" -> Request.Capabilities(id)
            "assist/show" -> {
                // Never accept prompts, direct submissions or permission to record from a page.
                val options = if (message.has("payload")) message.getJSONObject("payload") else JSONObject()
                if (options.keys().asSequence().any { it != "pipeline_id" && it != "start_listening" }) return null
                if (options.has("start_listening") && options.opt("start_listening") !is Boolean) return null
                val pipeline = options.opt("pipeline_id")
                when {
                    pipeline == null || pipeline == "preferred" || pipeline == "last_used" -> Request.ShowAssist(null)
                    pipeline is String && pipeline.matches(Regex("[A-Za-z0-9_-]{1,128}")) -> Request.ShowAssist(pipeline)
                    else -> null
                }
            }
            else -> null
        }
    }

    internal fun request(data: String): Request? {
        if (data.length > 2048) return null
        return runCatching {
            val envelope = JSONObject(data)
            val payload = envelope.getJSONObject("payload")
            when (envelope.getString("type")) {
                "externalBus" -> bus(payload)
                "assistDock" -> (payload.opt("visible") as? Boolean)?.let { Request.AssistDock(it) }
                "getExternalAuth" -> Request.Refresh.takeIf { payload.optString("callback") == "externalAuthSetToken" }
                "revokeExternalAuth" -> Request.Revoke.takeIf { payload.optString("callback") == "externalAuthRevokeToken" }
                else -> null
            }
        }.getOrNull()
    }

    fun install(
        view: WebView, scope: CoroutineScope, config: Configuration, site: Dashboard,
        current: () -> Boolean, problem: (Problem) -> Unit, signedOut: () -> Unit,
        showAssist: (String?) -> Unit, assistDock: (Boolean) -> Unit,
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
            val revoke = when (val request = request(message.data.orEmpty())) {
                null -> return@addWebMessageListener
                is Request.Capabilities -> return@addWebMessageListener reply.postMessage(request.reply())
                is Request.AssistDock -> return@addWebMessageListener assistDock(request.visible)
                is Request.ShowAssist -> return@addWebMessageListener showAssist(request.pipeline)
                Request.Refresh -> false
                Request.Revoke -> true
            }
            if (busy) return@addWebMessageListener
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
