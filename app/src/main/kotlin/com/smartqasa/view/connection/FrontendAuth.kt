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
            if (result.revoke) window.externalAuthRevokeToken(result.ok);
            else window.externalAuthSetToken(result.ok, result.token);
          };
          // Older frontends call these two methods instead of posting a V2 envelope.
          window.externalApp = {
            getExternalAuth(data) {
              bridge.postMessage(JSON.stringify({type:"getExternalAuth", payload:JSON.parse(data)}));
            },
            revokeExternalAuth(data) {
              bridge.postMessage(JSON.stringify({type:"revokeExternalAuth", payload:JSON.parse(data)}));
            }
          };
        }
    """.trimIndent()

    internal fun request(data: String): Boolean? {
        if (data.length > 2048) return null
        return runCatching {
            val envelope = JSONObject(data)
            val callback = envelope.getJSONObject("payload").getString("callback")
            when (envelope.getString("type")) {
                "getExternalAuth" -> false.takeIf { callback == "externalAuthSetToken" }
                "revokeExternalAuth" -> true.takeIf { callback == "externalAuthRevokeToken" }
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
            if (!main || busy || !current() || message.type != WebMessageCompat.TYPE_STRING ||
                Dashboard.parse(source.toString())?.origin != site.origin) return@addWebMessageListener
            val revoke = request(message.data.orEmpty()) ?: return@addWebMessageListener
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
