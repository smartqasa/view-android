package com.smartqasa.view

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import com.smartqasa.view.connection.Vault
import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.mobile.AlertOptions
import com.smartqasa.view.mobile.NotificationLedger
import java.net.URI

/** A tap may open an HA dashboard without changing the saved launch page. */
internal object NotificationNavigation {
    private const val ACTION = "com.smartqasa.view.NOTIFICATION_PAGE"
    private const val ENVELOPE = "notification_page"
    private val keyFormat = Regex("[a-f0-9]{32}:(?:body|[0-2])")
    private val dashboardSlug = Regex("[a-z0-9_]+(?:-[a-z0-9_]+)+")
    private val panels = setOf("lovelace", "dashboard", "portal", "overview", "home",
        "map", "energy", "history", "logbook", "calendar", "todo")

    fun route(site: Dashboard, path: String): Dashboard? {
        if (path.length !in 1..2048 || !path.startsWith('/') || path != path.trim()) return null
        val destination = site.withPath(path) ?: return null
        val uri = URI(destination.url)
        val panel = uri.rawPath.drop(1).substringBefore('/')
        if (panel.length > 128) return null
        if (uri.rawPath != "/" && panel !in panels &&
            (panel == "developer-tools" || !dashboardSlug.matches(panel))) return null
        if ('%' in uri.path || '\\' in uri.path || uri.path.count { it == '/' } != uri.rawPath.count { it == '/' } ||
            "//" in uri.path || uri.path.split('/').any { it == "." || it == ".." }) return null
        if (listOfNotNull(uri.path, uri.query, uri.fragment).any { part -> part.any(Char::isISOControl) }) return null
        return destination
    }

    // MainActivity is exported. Bind the exact dashboard path to a private, authenticated
    // envelope so knowing a receipt cannot create a different link or change registration.
    private fun binding(home: Configuration) = "notification-page:${home.installId}:${home.dashboard.origin}"
    private fun identity(home: Configuration, key: String) =
        Uri.fromParts("view-notification", NotificationLedger.key(home, "open:$key"), null)

    fun pending(context: Context, home: Configuration, path: String, key: String): PendingIntent? {
        if (!home.deliveryEnabled || !keyFormat.matches(key) || route(home.dashboard, path) == null) return null
        return runCatching {
            val envelope = Vault.seal("$key\n$path", binding(home), home.remote, home.internalOrigin)
            val intent = Intent(context, MainActivity::class.java).setAction(ACTION)
                .setData(identity(home, key)).putExtra(ENVELOPE, envelope)
            PendingIntent.getActivity(context, 0, intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        }.getOrNull()
    }

    fun tap(context: Context, home: Configuration, intent: Intent?): Tap? {
        if (intent?.action != ACTION || !home.deliveryEnabled ||
            intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return null
        return runCatching {
            val envelope = intent.getStringExtra(ENVELOPE)?.takeIf { it.length in 1..12000 } ?: return null
            val value = Vault.open(envelope, binding(home), home.remote, home.internalOrigin)
            val key = value.substringBefore('\n')
            val path = value.substringAfter('\n', "")
            if (!keyFormat.matches(key) || intent.data != identity(home, key) || route(home.dashboard, path) == null)
                return null
            Tap(home, key.substringBefore(':'), path).takeIf { it.current(context, home) }
        }.getOrNull()
    }

    class Tap(private val source: Configuration, private val receipt: String, private val path: String) {
        private val deadline = SystemClock.elapsedRealtime() + 30_000L

        fun current(context: Context, home: Configuration): Boolean {
            if (SystemClock.elapsedRealtime() >= deadline || !source.sameDelivery(home) ||
                !home.deliveryEnabled || !NotificationLedger.current(context, home, receipt)) return false
            val options = AlertOptions(context)
            return options.permitted() && options.enabled(home, "messages") &&
                options.enabled(home, "actions")
        }

        // The route may have changed between posting and tapping, or while View was resuming.
        fun destination(context: Context, home: Configuration, site: Dashboard, network: String?): Dashboard? {
            if (!current(context, home) || !home.permitsAppTap(site, network)) return null
            return route(site, path)
        }
    }
}
