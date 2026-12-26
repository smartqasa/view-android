package com.smartqasa.view.connection

import android.webkit.WebView
import androidx.webkit.WebMessageCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.smartqasa.view.Configuration
import com.smartqasa.view.assist.PortalSpeech
import com.smartqasa.view.browser.PortalPower
import com.smartqasa.view.browser.Problem
import com.smartqasa.view.browser.CameraTalk
import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.kiosk.PortalClock
import com.smartqasa.view.kiosk.PortalVolume
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** Reply to the requesting document only. No secret is interpolated into executable JavaScript. */
object FrontendAuth {
    private const val BRIDGE = "externalAppV2"

    private fun script(sidebar: String, voice: String, camera: String) = """
        if (window === window.top) {
          const bridge = window.externalAppV2;
          const portalVoice = $voice;
          const portalCamera = $camera;
          let settingsInstalled = false;
          bridge.onmessage = event => {
            const result = JSON.parse(event.data);
            if (result.bus) window.externalBus(result.bus);
            else if (result.portalVoice) portalVoice(result.portalVoice);
            else if (result.portalCamera) portalCamera?.(result.portalCamera);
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

    private fun busReply(id: Int, result: Any?, error: String): String {
        val message = JSONObject().put("id", id).put("type", "result").put("success", result != null)
        if (result == null) message.put("error", JSONObject()
            .put("code", error).put("message", "Device control unavailable."))
        else message.put("result", result)
        return JSONObject().put("bus", message).toString()
    }

    internal sealed interface Request {
        data object Settings : Request
        data object Refresh : Request
        data object Revoke : Request
        data class Camera(val command: CameraTalk.Command) : Request
        data class ShowAssist(val pipeline: String?) : Request
        data class Voice(val id: Int, val action: PortalSpeech.Command?) : Request {
            fun reply(ok: Boolean) = busReply(id, JSONObject().put("ok", ok), "voice_unavailable")
        }
        data class Volume(val id: Int, val action: PortalVolume?) : Request {
            fun reply(result: JSONObject?) = busReply(id, result, "volume_unavailable")
        }
        data class Clock(val id: Int, val action: PortalClock.Action?) : Request {
            fun reply(ok: Boolean) = busReply(id, true.takeIf { ok }, "clock_unavailable")
        }

        // HA waits for this result before requesting a token.
        data class Capabilities(val id: Int) : Request {
            fun reply(routeApproved: Boolean, voiceApproved: Boolean = routeApproved): String = JSONObject().put("bus", JSONObject()
                .put("id", id).put("type", "result").put("success", true)
                .put("result", JSONObject().put("hasAssist", true)
                    .put("hasSettingsScreen", true).put("smartqasaView", true)
                    .put("smartqasaViewKiosk", com.smartqasa.view.Product.kiosk)
                    .apply {
                        if (voiceApproved) {
                            put("smartqasaPortalVoice", true)
                            put("smartqasaPortalVoiceVolume", true)
                            put("smartqasaPortalVoiceFollowUp", true)
                            put("smartqasaPortalVoiceVolumeHold", true)
                            put("smartqasaPortalVoicePlaybackStart", true)
                        }
                        if (com.smartqasa.view.Product.kiosk) {
                            put("smartqasaPortalMotion", true)
                            put("smartqasaPortalBrightness", routeApproved)
                            if (routeApproved) {
                                put("smartqasaViewCamera", true)
                                put("smartqasaViewCameraTalk", true)
                                put("smartqasaPortalVolume", true)
                                put("smartqasaPortalClock", true)
                            }
                        }
                    }
                    .put("smartqasaAppLaunch", true))).toString()
        }
    }

    private fun bus(message: JSONObject): Request? {
        val id = message.opt("id") as? Int ?: return null
        if (id <= 0) return null
        return when (message.optString("type")) {
            "config/get" -> Request.Capabilities(id)
            PortalSpeech.TYPE -> Request.Voice(id, PortalSpeech.parse(message))
            PortalVolume.GET, PortalVolume.SET -> Request.Volume(id, PortalVolume.parse(message))
            PortalClock.PLAY, PortalClock.STOP -> Request.Clock(id, PortalClock.parse(message))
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
        // A spoken response can contain 1,000 JSON-escaped UTF-16 units.
        if (data.length > 6400) return null
        return runCatching {
            val envelope = JSONObject(data)
            val payload = envelope.getJSONObject("payload")
            if (data.length > 2048 && (envelope.opt("type") != "externalBus" ||
                payload.opt("type") != PortalSpeech.TYPE)) return null
            when (envelope.getString("type")) {
                "portalCameraTalk" -> if (envelope.length() == 2)
                    CameraTalk.parse(payload)?.let { Request.Camera(it) } else null
                "externalBus" -> when (val request = bus(payload)) {
                    Request.Settings -> request.takeIf { envelope.length() == 2 }
                    is Request.Voice -> if (envelope.length() == 2) request else request.copy(action = null)
                    is Request.Volume -> if (envelope.length() == 2) request else request.copy(action = null)
                    is Request.Clock -> if (envelope.length() == 2) request else request.copy(action = null)
                    else -> request
                }
                "getExternalAuth" -> Request.Refresh.takeIf { payload.optString("callback") == "externalAuthSetToken" }
                "revokeExternalAuth" -> Request.Revoke.takeIf { payload.optString("callback") == "externalAuthRevokeToken" }
                else -> null
            }
        }.getOrNull()
    }

    /** One main-thread front-end session. Revoke invalidates every pending token immediately. */
    internal class Tokens(
        private val scope: CoroutineScope,
        private val current: () -> Boolean,
        private val authenticated: () -> Unit,
        private val signedOut: () -> Unit,
        private val problem: (Problem) -> Unit,
        private val exchange: suspend (Boolean) -> JSONObject?,
    ) {
        private val serial = Mutex()
        private var ended = false

        fun request(revoke: Boolean, reply: (String) -> Unit) {
            fun respond(ok: Boolean, token: JSONObject? = null) {
                if (!current()) return
                val message = JSONObject().put("revoke", revoke).put("ok", ok).put("token", token)
                // WebView may disappear between the document check and the reply.
                try { reply(message.toString()) } catch (_: RuntimeException) { }
            }
            if (ended) return respond(false)
            if (revoke) {
                ended = true
                // Local sign-out must survive a stalled server, cancelled scope or destroyed document.
                signedOut()
            }
            scope.launch {
                serial.withLock {
                    if (!revoke && (ended || !current())) return@withLock respond(false)
                    val token = try {
                        exchange(revoke)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        respond(false)
                        if (!ended && current()) problem(error.asProblem())
                        return@withLock
                    }
                    if (!revoke && ended) return@withLock respond(false)
                    respond(true, token)
                    if (!revoke && !ended && current()) authenticated()
                }
            }
        }
    }

    internal fun install(
        view: WebView, scope: CoroutineScope, config: Configuration, site: Dashboard, routes: HomeRoutes,
        current: () -> Boolean, problem: (Problem) -> Unit, signedOut: () -> Unit,
        showAssist: (String?) -> Unit, showSettings: () -> Unit, authenticated: () -> Unit,
        voice: (PortalSpeech.Command, (Boolean) -> Unit, (JSONObject) -> Unit) -> Unit,
        camera: (CameraTalk.Command, (JSONObject) -> Unit) -> Unit,
        volume: (PortalVolume, (JSONObject?) -> Unit) -> Unit,
        clock: (PortalClock.Action, (Boolean) -> Unit) -> Unit,
        dashboardLaunch: Boolean = true,
    ) {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER) ||
            !WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            problem(Problem.WEBVIEW)
            return
        }
        val allowed = setOf(site.origin)
        val tokens = Tokens(scope, current, authenticated, signedOut, problem) { revoke ->
            withContext(Dispatchers.IO) {
                val secret = config.openCredential()
                val api = HomeAssistant(site) { routes.check(config, site) }
                if (revoke) {
                    api.revoke(secret)
                    null
                } else api.refresh(secret)
            }
        }
        WebViewCompat.addWebMessageListener(view, BRIDGE, allowed) { _, message, source, main, reply ->
            if (!main || !current() || message.type != WebMessageCompat.TYPE_STRING ||
                Dashboard.parse(source.toString())?.origin != site.origin) return@addWebMessageListener
            fun respond(value: String) {
                // Only reply to this document, even if navigation overtakes the check.
                try { reply.postMessage(value) } catch (_: RuntimeException) { }
            }
            val revoke = when (val request = request(message.data.orEmpty())) {
                null -> return@addWebMessageListener
                is Request.Camera -> return@addWebMessageListener camera(request.command) { event ->
                    respond(JSONObject().put("portalCamera", event).toString())
                }
                is Request.Capabilities -> {
                    val network = routes.currentFor(config.network)
                    return@addWebMessageListener respond(request.reply(PortalPower.approved(config, site, network),
                        config.permitsAppTap(site, network)))
                }
                is Request.Voice -> {
                    val action = request.action ?: return@addWebMessageListener respond(request.reply(false))
                    return@addWebMessageListener voice(action, { respond(request.reply(it)) }) { event ->
                        respond(JSONObject().put("portalVoice", event).toString())
                    }
                }
                is Request.ShowAssist -> return@addWebMessageListener showAssist(request.pipeline)
                is Request.Volume -> {
                    val action = request.action ?: return@addWebMessageListener respond(request.reply(null))
                    return@addWebMessageListener volume(action) { respond(request.reply(it)) }
                }
                is Request.Clock -> {
                    val action = request.action ?: return@addWebMessageListener respond(request.reply(false))
                    return@addWebMessageListener clock(action) { respond(request.reply(it)) }
                }
                Request.Settings -> return@addWebMessageListener showSettings()
                Request.Refresh -> false
                Request.Revoke -> true
            }
            tokens.request(revoke) { reply.postMessage(it) }
        }
        val sidebar = view.resources.openRawResource(com.smartqasa.view.R.raw.view_settings)
            .bufferedReader().use { it.readText() }
        val mic = view.resources.openRawResource(com.smartqasa.view.R.raw.portal_voice)
            .bufferedReader().use { it.readText().trim() }
        val popup = if (com.smartqasa.view.Product.kiosk && config.display.kiosk)
            view.resources.openRawResource(com.smartqasa.view.R.raw.portal_camera)
                .bufferedReader().use { it.readText().trim() }
        else "null"
        WebViewCompat.addDocumentStartJavaScript(view, script(sidebar, mic, popup), allowed)
        if (dashboardLaunch && com.smartqasa.view.Product.kiosk && config.display.kiosk &&
            (site.path == "/" || PortalPower.onPortal(site, site.url))) {
            val recovery = view.resources.openRawResource(com.smartqasa.view.R.raw.portal_return)
                .bufferedReader().use { it.readText() }
            WebViewCompat.addDocumentStartJavaScript(view, recovery, allowed)
        }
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
