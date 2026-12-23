package com.smartqasa.view.mobile

import android.content.Context
import androidx.core.content.edit
import com.smartqasa.view.BuildConfig
import com.smartqasa.view.Configuration
import com.smartqasa.view.SettingsStore
import java.security.MessageDigest
import java.time.Instant

/** Local result codes only. Never accept network addresses, exception text, notification contents or readings. */
internal object DiagnosticHistory {
    private const val LIMIT = 100
    private const val RETENTION = 48 * 60 * 60 * 1_000L
    private val allowed = mapOf(
        "connection" to setOf("connecting", "connected", "reconnected", "disconnected", "offline",
            "network", "timeout", "server", "certificate", "permission", "address", "authentication",
            "authorization", "registration", "unavailable", "invalid_report", "invalid"),
        "sensor" to setOf("sent", "rejected", "failed"),
        "notification" to setOf("posted", "blocked", "cleared", "failed", "channel_removed",
            "speech_requested", "speech_stopped", "command_accepted", "unsupported"),
        "test" to setOf("success", "no_network", "no_route", "sign_in", "registration", "timeout", "failed", "changed"),
    )
    internal data class Entry(val time: Long, val kind: String, val result: String)

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences("diagnostic_history", 0)

    // The scope is never included in the event log or its export.
    private fun scope(home: Configuration) = MessageDigest.getInstance("SHA-256")
        .digest((home.dashboard.origin + "\u0000" + home.installId).toByteArray())
        .joinToString("") { "%02x".format(it) }

    private fun current(context: Context, home: Configuration) = home.registered &&
        SettingsStore(context.applicationContext).read()?.sameDelivery(home) == true

    /** Validate on both sides of storage. An old or damaged record cannot leak through an export. */
    private fun read(raw: String, now: Long): List<Entry> = raw.lineSequence().mapNotNull { line ->
        val parts = line.split('|', limit = 3)
        if (parts.size != 3 || allowed[parts[1]]?.contains(parts[2]) != true) return@mapNotNull null
        val time = parts[0].toLongOrNull()?.takeIf { it in (now - RETENTION)..now } ?: return@mapNotNull null
        Entry(time, parts[1], parts[2])
    }.take(LIMIT).toList()

    private fun encode(events: List<Entry>) = events.joinToString("\n") { "${it.time}|${it.kind}|${it.result}" }

    @Synchronized
    fun retain(context: Context, home: Configuration) {
        val store = prefs(context)
        val owner = store.getString("scope", null) ?: return
        if (home.installId == null || owner != scope(home)) store.edit { clear() }
        else if (home.registered) entries(context, home)
    }

    @Synchronized
    fun record(context: Context, home: Configuration, kind: String, result: String) {
        if (allowed[kind]?.contains(result) != true || !current(context, home)) return
        val now = System.currentTimeMillis()
        val store = prefs(context)
        val owner = scope(home)
        val previous = if (owner == store.getString("scope", null)) read(store.getString("events", "").orEmpty(), now)
            else emptyList()
        val events = listOf(Entry(now, kind, result)) + previous.take(LIMIT - 1)
        store.edit {
            putString("scope", owner)
            putString("events", encode(events))
        }
    }

    @Synchronized
    fun entries(context: Context, home: Configuration): List<Entry> {
        val store = prefs(context)
        if (!current(context, home) || store.getString("scope", null) != scope(home)) return emptyList()
        val raw = store.getString("events", "").orEmpty()
        val events = read(raw, System.currentTimeMillis())
        val cleaned = encode(events)
        if (raw != cleaned) store.edit { putString("events", cleaned) }
        return events
    }

    @Synchronized
    fun clear(context: Context, home: Configuration) {
        val store = prefs(context)
        if (current(context, home) && store.getString("scope", null) == scope(home)) store.edit { clear() }
    }

    fun export(context: Context, home: Configuration): String? {
        val log = entries(context, home)
        if (log.isEmpty()) return null
        return buildString {
            appendLine("SmartQasa View ${BuildConfig.VERSION_NAME}")
            appendLine("Time (UTC) · Category · Result")
            for (entry in log) appendLine("${Instant.ofEpochMilli(entry.time)} · ${entry.kind} · ${entry.result}")
        }
    }
}
