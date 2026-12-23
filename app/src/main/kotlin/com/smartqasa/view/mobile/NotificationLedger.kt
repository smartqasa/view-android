package com.smartqasa.view.mobile

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.util.Base64
import androidx.core.content.edit
import com.smartqasa.view.Configuration
import com.smartqasa.view.R
import java.security.MessageDigest

/**
 * Android can retain a PendingIntent longer than the View process. Persist only
 * opaque registration/tag identities, random receipts and deadlines. All updates
 * run on Main. A replacement invalidates the previous receipt before posting.
 */
internal object NotificationLedger {
    const val ID = 83
    private const val PREFIX = "view.msg."
    private const val SUMMARY_ID = 84
    private const val SUMMARY = "view.group."
    private const val DAY = 86_400L
    private val validReceipt = Regex("[0-9a-f]{32}")
    private fun records(context: Context) =
        context.getSharedPreferences("view_message_receipts", Context.MODE_PRIVATE)

    private fun digest(value: String): String = Base64.encodeToString(
        MessageDigest.getInstance("SHA-256").digest(value.toByteArray()),
        Base64.NO_PADDING or Base64.NO_WRAP or Base64.URL_SAFE)

    fun scope(home: Configuration) = digest(home.dashboard.origin + "\u0000" + requireNotNull(home.installId))
    fun key(home: Configuration, name: String) = scope(home) + "." + digest(name)
    fun tagged(home: Configuration, tag: String) = PREFIX + key(home, "tag:$tag")

    fun record(context: Context, home: Configuration, receipt: String, tag: String?, timeout: Long): String {
        require(validReceipt.matches(receipt))
        val slot = if (tag == null) PREFIX + key(home, "notice:$receipt") else tagged(home, tag)
        val now = System.currentTimeMillis()
        val deadline = now + (if (timeout > 0) minOf(timeout, DAY) else DAY) * 1000
        val store = records(context)
        val previous = store.all.filterKeys { it.startsWith(PREFIX) }
        store.edit {
            previous.forEach { (key, value) ->
                if (((value as? String)?.substringAfter(':')?.toLongOrNull() ?: 0L) <= now) remove(key)
            }
            if (previous.size >= 128 && slot !in previous) {
                previous.minByOrNull { (_, value) -> value.toString().substringAfter(':') }?.let { remove(it.key) }
            }
            putString(slot, "$receipt:$deadline")
        }
        return slot
    }

    fun slot(context: Context, home: Configuration, receipt: String): String? {
        if (home.installId == null || !validReceipt.matches(receipt)) return null
        val prefix = PREFIX + scope(home) + "."
        return records(context).all.entries.firstOrNull { (key, value) ->
            key.startsWith(prefix) && value is String && value.startsWith("$receipt:") &&
                (value.substringAfter(':').toLongOrNull() ?: 0) > System.currentTimeMillis()
        }?.key
    }

    fun current(context: Context, home: Configuration, receipt: String) = slot(context, home, receipt) != null

    fun remove(context: Context, slot: String) {
        if (slot.startsWith(PREFIX)) records(context).edit { remove(slot) }
    }

    // Only a delete intent may consume a receipt as a user dismissal. Invalidate
    // it before waiting on the socket so late image loads and repeated intents lose.
    fun consumeDismissal(context: Context, home: Configuration, receipt: String): Boolean {
        val slot = slot(context, home, receipt) ?: return false
        remove(context, slot)
        group(context, slot, null)
        return true
    }

    fun cancel(context: Context, slot: String) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.cancel(slot, ID)
        group(context, slot, null)
    }

    // Android needs a group summary to nest multiple alerts. Keep it silent
    // and let Android render the children. Never retain their titles or text.
    fun group(context: Context, slot: String, posted: Notification?) {
        runCatching {
            val manager = context.getSystemService(NotificationManager::class.java)
            val active = manager.activeNotifications
            val children = active.filter { it.id == ID && it.tag != slot && it.tag?.startsWith(PREFIX) == true }
            val summaries = active.filter { it.id == SUMMARY_ID && it.tag?.startsWith(SUMMARY) == true }
            for (summary in summaries) {
                val group = summary.notification.group
                if (group != posted?.group && children.none { it.notification.group == group })
                    manager.cancel(summary.tag, SUMMARY_ID)
            }
            val group = posted?.group ?: return
            val others = children.filter { it.notification.group == group }
            if (others.isEmpty() && summaries.none { it.notification.group == group }) return
            val summary = Notification.Builder(context, posted.channelId)
                .setSmallIcon(R.drawable.ic_roof).setContentTitle(context.getString(R.string.notifications))
                .setGroup(group).setGroupSummary(true).setGroupAlertBehavior(Notification.GROUP_ALERT_CHILDREN)
                .setVisibility(Notification.VISIBILITY_PRIVATE).setOnlyAlertOnce(true)
            if (posted.timeoutAfter > 0 && others.all { it.notification.timeoutAfter > 0 }) {
                val last = others.maxOfOrNull { it.postTime + it.notification.timeoutAfter } ?: 0L
                summary.setTimeoutAfter(maxOf(posted.timeoutAfter, last - System.currentTimeMillis()) + 2_000)
            }
            manager.notify(SUMMARY + group, SUMMARY_ID, summary.build())
        }
    }

    fun clear(context: Context) {
        records(context).edit { clear() }
        val manager = context.getSystemService(NotificationManager::class.java)
        // Do not cancel the foreground service, active tracking or Find my phone.
        runCatching {
            manager.activeNotifications.filter {
                it.id == ID && it.tag?.startsWith(PREFIX) == true ||
                    it.id == SUMMARY_ID && it.tag?.startsWith(SUMMARY) == true
            }.forEach { manager.cancel(it.tag, it.id) }
        }
    }
}
