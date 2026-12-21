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

    private fun script(sidebar: String) = """
        if (window === window.top) {
          const bridge = window.externalAppV2;
          let settingsInstalled = false;
          bridge.onmessage = event => {
            const result = JSON.parse(event.data);
            if (result.bus) window.externalBus(result.bus);
            else if (result.revoke) window.externalAuthRevokeToken(result.ok);
            else {
              window.externalAuthSetToken(result.ok, result.token);
              if (result.ok && !settingsInstalled) {
                settingsInstalled = true;
                $sidebar
              }
            }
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
        data object Settings : Request
        data object Refresh : Request
        data object Revoke : Request
        data class ShowAssist(val pipeline: String?) : Request

        // HA waits for this result before requesting a token.
        data class Capabilities(val id: Int) : Request {
            fun reply(): String = JSONObject().put("bus", JSONObject()
                .put("id", id).put("type", "result").put("success", true)
                .put("result", JSONObject().put("hasAssist", true)
                    .put("hasSettingsScreen", true).put("smartqasaView", true)
                    .put("smartqasaViewKiosk", com.smartqasa.view.Product.kiosk)
                    .apply { if (com.smartqasa.view.Product.kiosk) put("smartqasaDashMotion", true) }
                    .put("smartqasaAppLaunch", true))).toString()
        }
    }

    private fun bus(message: JSONObject): Request? {
        val id = message.opt("id") as? Int ?: return null
        if (id <= 0) return null
        return when (message.optString("type")) {
            "config/get" -> Request.Capabilities(id)
            "config_screen/show" -> Request.Settings.takeIf { message.length() == 2 }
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
                "externalBus" -> bus(payload)?.takeIf { it != Request.Settings || envelope.length() == 2 }
                "getExternalAuth" -> Request.Refresh.takeIf { payload.optString("callback") == "externalAuthSetToken" }
                "revokeExternalAuth" -> Request.Revoke.takeIf { payload.optString("callback") == "externalAuthRevokeToken" }
                else -> null
            }
        }.getOrNull()
    }

    internal fun install(
        view: WebView, scope: CoroutineScope, config: Configuration, site: Dashboard, routes: HomeRoutes,
        current: () -> Boolean, problem: (Problem) -> Unit, signedOut: () -> Unit,
        showAssist: (String?) -> Unit, showSettings: () -> Unit, authenticated: () -> Unit,
    ) {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER) ||
            !WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            problem(Problem.WEBVIEW)
            return
        }
        val allowed = setOf(site.origin)
        var busy = false
        WebViewCompat.addWebMessageListener(view, BRIDGE, allowed) { _, message, source, main, reply ->
            if (!main || !current() || message.type != WebMessageCompat.TYPE_STRING ||
                Dashboard.parse(source.toString())?.origin != site.origin) return@addWebMessageListener
            val revoke = when (val request = request(message.data.orEmpty())) {
                null -> return@addWebMessageListener
                is Request.Capabilities -> return@addWebMessageListener reply.postMessage(request.reply())
                is Request.ShowAssist -> return@addWebMessageListener showAssist(request.pipeline)
                Request.Settings -> return@addWebMessageListener showSettings()
                Request.Refresh -> false
                Request.Revoke -> true
            }
            if (busy) return@addWebMessageListener
            busy = true
            scope.launch {
                val result = runCatching {
                    withContext(Dispatchers.IO) {
                        val secret = config.openCredential()
                        val api = HomeAssistant(site) { routes.check(config, site) }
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
                    else -> authenticated()
                }
            }
        }
        val sidebar = view.resources.openRawResource(com.smartqasa.view.R.raw.view_settings)
            .bufferedReader().use { it.readText() }
        WebViewCompat.addDocumentStartJavaScript(view, script(sidebar), allowed)
        if (config.display.kiosk == com.smartqasa.view.Product.kiosk) {
            WebViewCompat.addDocumentStartJavaScript(view, """
                if (window === window.top) (() => {
                    let tap, at;
                    addEventListener('click', e => {
                        if (!e.isTrusted) return;
                        tap = e.composedPath().find(node => node.localName === 'a')?.href;
                        at = performance.now();
                    }, true);
                    Object.defineProperty(window, '__viewTakeAppTap', {value: () => {
                        const url = tap;
                        tap = null;
                        return performance.now() - at < 1200 && url;
                    }});
                })();
            """.trimIndent(), allowed)
        }
    }
}
