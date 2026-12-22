package com.smartqasa.view.connection

import com.smartqasa.view.browser.Problem
import com.smartqasa.view.core.Authorization
import com.smartqasa.view.core.Dashboard
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import javax.net.ssl.SSLException
import org.json.JSONObject

class ConnectionFailure(val problem: Problem) : IOException()

class Grant(
    val access: String,
    val refresh: String,
    val expiresIn: Int,
    val dashboardOnly: Boolean = false,
    val serverName: String? = null,
)

/** Run on a worker. All endpoints are relative to the selected origin, never a form or discovery path. */
class HomeAssistant(private val site: Dashboard, private val checkRoute: () -> Unit) {
    private fun call(
        endpoint: String,
        body: String? = null,
        access: String? = null,
    ): JSONObject {
        // Authorization includes two requests. Validate here so the config fetch,
        // token refresh and revocation all use the same route rule.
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
                        "application/x-www-form-urlencoded")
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
        check(config.getString("version").isNotBlank())
        // Use the signed-in server's own component inventory. A failed registration,
        // timeout, malformed response or old installed integration is not a plain home.
        val components = config.optJSONArray("components")
        val plain = components != null && (0 until components.length()).all {
            components.opt(it) is String && components.opt(it) != "smartqasa_view"
        }
        return Grant(access, refresh, lifetime, dashboardOnly = plain,
            serverName = registrationLabel(config.opt("location_name") as? String))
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
    is ViewFailure -> when (reason) {
        ViewError.MISSING -> Problem.INTEGRATION
        ViewError.AUTHORIZATION -> Problem.SESSION
        else -> Problem.REGISTRATION
    }
    is SSLException -> Problem.CERTIFICATE
    is java.security.GeneralSecurityException -> Problem.SESSION
    is org.json.JSONException -> Problem.NOT_HOME
    else -> Problem.SERVER
}
