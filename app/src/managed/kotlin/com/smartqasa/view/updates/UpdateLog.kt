package com.smartqasa.view.updates

import android.content.Context
import androidx.core.content.edit
import com.smartqasa.view.BuildConfig
import com.smartqasa.view.Configuration

internal class UpdateLog(context: Context, private val channel: Boolean = false) {
    private val prefs = context.getSharedPreferences("view_updates", Context.MODE_PRIVATE)
    val pending get() = prefs.getInt("session", -1)
    private val target get() = prefs.getInt("target", -1)
    private val name get() = prefs.getString("targetName", null)
    private fun matches(beta: Boolean) = prefs.contains("checked") && prefs.getBoolean("beta", false) == beta
    fun checked(beta: Boolean) = if (matches(beta)) prefs.getLong("checked", 0L) else 0L
    val lastAttempt get() = prefs.getLong("attempt", 0L)
    val lastNight get() = prefs.getString("night", null)

    fun attempt(now: Long, night: String?) = prefs.edit {
        putLong("attempt", now)
        if (night != null) putString("night", night)
    }

    fun status(value: String) = prefs.edit {
        putString("status", value)
        putBoolean("statusBeta", channel)
    }
    fun found(release: Release?, beta: Boolean, now: Long) = prefs.edit {
        putLong("checked", now)
        putBoolean("beta", beta)
        putString("latest", release?.name)
        putInt("code", release?.code ?: 0)
    }

    fun report(config: Configuration): UpdateReport {
        val known = matches(config.beta)
        val latest = if (known) prefs.getString("latest", null) ?: "No release" else "Not checked"
        val available = known && prefs.getInt("code", 0) > BuildConfig.VERSION_CODE
        val status = if (prefs.contains("statusBeta") && prefs.getBoolean("statusBeta", false) == config.beta)
            prefs.getString("status", null) else null
        return UpdateReport(latest, available, status ?: "Not checked",
            if (config.beta) "Beta" else "Stable", config.overnight, config.remoteUpdates)
    }

    @Suppress("UseKtx") // Commit must succeed on disk before the installer can replace our process.
    fun commit(id: Int, release: Release) {
        check(pending < 0)
        check(prefs.edit().putInt("session", id).putInt("target", release.code)
            .putString("targetName", release.name).putLong("submitted", System.currentTimeMillis())
            .putBoolean("statusBeta", channel).putString("status", "Installing " + release.name).commit())
    }

    @Suppress("UseKtx") // A successful commit consumes the single-use relaunch request.
    private fun finish(message: String) = prefs.edit().remove("session").remove("target")
        .remove("targetName").remove("submitted").putString("status", message).commit()

    fun failSession(id: Int, message: String) {
        if (pending == id && id >= 0) finish(message)
    }

    /** Returns true exactly once for an upgrade confirmed by the running application itself. */
    fun reconcile(now: Long, code: Int = BuildConfig.VERSION_CODE, version: String = BuildConfig.VERSION_NAME): Boolean {
        if (pending < 0) return false
        if (target == code && name == version) return finish("Installed $version")
        if (now - prefs.getLong("submitted", 0L) !in 0L..900_000L) finish("Installation not confirmed")
        return false
    }
}
