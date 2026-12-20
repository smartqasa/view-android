package com.smartqasa.view.connection

import android.os.Build
import com.smartqasa.view.BuildConfig
import com.smartqasa.view.browser.Problem
import com.smartqasa.view.core.Authorization
import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.core.linkOrigin
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import javax.net.ssl.SSLException
import org.json.JSONObject

class ConnectionFailure(val problem: Problem) : IOException()

class Grant(val access: String, val refresh: String, val expiresIn: Int, val canRegister: Boolean)
class Registration(val webhook: String, val remote: String?)

/** Run on a worker. All endpoints are relative to the selected origin, never a form or discovery path. */
class HomeAssistant(private val site: Dashboard, private val checkRoute: () -> Unit) {
    private fun call(
        endpoint: String,
        body: String? = null,
        access: String? = null,
        json: Boolean = false,
    ): JSONObject {
        // Authorization includes two requests. Validate here so the config fetch,
        // registration, token refresh and webhooks all use the same route rule.
        checkRoute()
        val connection = URL(site.origin + endpoint).openConnection() as HttpURLConnection
        try {
            with(connection) {
                instanceFollowRedirects = false
                connectTimeout = 10_000
                readTimeout = 15_000
                useCaches = false
                setRequestProperty("Accept", "application/json")
                if (access != null) setRequestProperty("Authorization", "Bearer $access")
                if (body != null) {
                    doOutput = true
                    requestMethod = "POST"
                    setRequestProperty("Content-Type",
                        if (json) "application/json" else "application/x-www-form-urlencoded")
                    val bytes = body.toByteArray()
                    setFixedLengthStreamingMode(bytes.size)
                    checkRoute()
                    outputStream.use { it.write(bytes) }
                }
                checkRoute()
                val status = responseCode
                if (status !in 200..299) throw ConnectionFailure(when {
                    status in 300..399 -> Problem.REDIRECT
                    endpoint == "/auth/token" && status in listOf(400, 401, 403) -> Problem.SESSION
                    endpoint == "/api/mobile_app/registrations" -> Problem.REGISTRATION
                    else -> Problem.http(status)
                })
                if (endpoint == "/auth/revoke") return JSONObject()
                val response = inputStream.bufferedReader().use { reader ->
                    val block = CharArray(4096)
                    val text = StringBuilder()
                    while (true) {
                        val count = reader.read(block)
                        if (count < 0) break
                        if (text.length + count > 2_000_000) throw ConnectionFailure(Problem.SERVER)
                        text.append(block, 0, count)
                    }
                    text.toString()
                }
                return if (response.isBlank()) JSONObject() else JSONObject(response)
            }
        } finally {
            connection.disconnect()
        }
    }

    private fun tokens(form: String) = call("/auth/token",
        form + "&client_id=" + Authorization.encode(Authorization.CLIENT))

    fun authorize(code: String): Grant {
        val tokens = tokens("grant_type=authorization_code&code=" + Authorization.encode(code))
        val access = tokens.getString("access_token")
        val refresh = tokens.getString("refresh_token")
        val lifetime = tokens.getInt("expires_in")
        check(access.isNotBlank() && refresh.isNotBlank() && lifetime > 0)
        val config = call("/api/config", access = access)
        val components = config.getJSONArray("components")
        check(config.getString("version").isNotBlank())
        val canRegister = (0 until components.length()).any { components.optString(it) == "mobile_app" }
        return Grant(access, refresh, lifetime, canRegister)
    }

    fun register(grant: Grant, name: String, id: String): Registration {
        val device = JSONObject()
            .put("app_id", "com.smartqasa.view").put("app_name", "SmartQasa View")
            .put("app_version", BuildConfig.VERSION_NAME).put("device_id", id).put("device_name", name)
            .put("manufacturer", Build.MANUFACTURER).put("model", Build.MODEL)
            .put("os_name", "Android").put("os_version", "Android " + Build.VERSION.RELEASE + " · View " + BuildConfig.VERSION_NAME)
            .put("app_data", JSONObject().put("push_websocket_channel", true))
            .put("supports_encryption", false)
        val reply = call("/api/mobile_app/registrations", device.toString(), grant.access, true)
        val hook = reply.optString("webhook_id")
        if (!validHook(hook)) throw ConnectionFailure(Problem.REGISTRATION)
        return Registration(hook, linkOrigin(reply.optString("remote_ui_url")))
    }

    private fun validHook(id: String) = id.matches(Regex("[a-zA-Z0-9_-]{16,512}"))

    fun webhook(id: String, type: String, data: Any): JSONObject {
        require(validHook(id))
        val body = JSONObject().put("type", type).put("data", data)
        return call("/api/webhook/$id", body.toString(), json = true)
    }

    fun refresh(secret: String): JSONObject {
        val result = tokens("grant_type=refresh_token&refresh_token=" + Authorization.encode(secret))
        val access = result.getString("access_token")
        val seconds = result.getInt("expires_in")
        check(access.isNotBlank() && seconds > 0)
        return JSONObject().put("access_token", access).put("expires_in", seconds)
    }

    fun revoke(secret: String) {
        call("/auth/revoke", "token=" + Authorization.encode(secret))
    }
}

fun Throwable.asProblem(): Problem = when (this) {
    is ConnectionFailure -> problem
    is SSLException -> Problem.CERTIFICATE
    is java.security.GeneralSecurityException -> Problem.SESSION
    is org.json.JSONException -> Problem.NOT_HOME
    else -> Problem.SERVER
}
