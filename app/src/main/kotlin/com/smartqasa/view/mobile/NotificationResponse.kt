package com.smartqasa.view.mobile

import android.app.KeyguardManager
import android.app.Notification
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.widget.Toast
import com.smartqasa.view.Configuration
import com.smartqasa.view.NotificationNavigation
import com.smartqasa.view.R
import com.smartqasa.view.SettingsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.json.JSONObject

/** Explicit, non-exported target. Only inline replies need a mutable system intent. */
class NotificationResponse : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val home = SettingsStore(context).read() ?: return
        val receipt = intent.getStringExtra("receipt") ?: return
        if (intent.action == DISMISS) {
            if (!NotificationLedger.consumeDismissal(context, home, receipt) || receipt in inFlight ||
                !intent.getBooleanExtra("report", false)) return
            val app = context.applicationContext
            val result = goAsync()
            CoroutineScope(Dispatchers.Main.immediate).launch {
                try {
                    runCatching {
                        Delivery.notificationCleared(home, receipt) {
                            permitted(app, home, action = false) && SettingsStore(app).read()?.sameDelivery(home) == true
                        }
                    }
                } finally {
                    result?.finish()
                }
            }
            return
        }
        if (intent.action != RESPONSE || !permitted(context, home)) return
        val slot = NotificationLedger.slot(context, home, receipt) ?: return
        val name = intent.getStringExtra("name")?.takeIf { it.length in 1..128 } ?: return
        if (intent.getBooleanExtra("unlock", false) &&
            context.getSystemService(KeyguardManager::class.java).isDeviceLocked) {
            Toast.makeText(context, R.string.notification_unlock, Toast.LENGTH_SHORT).show()
            return
        }
        val reply = if (intent.getBooleanExtra("reply", false)) {
            RemoteInput.getResultsFromIntent(intent)?.getCharSequence(REPLY)?.toString()
                ?.takeIf { it.isNotBlank() && it.length <= 4000 } ?: return
        } else null
        if (!inFlight.add(receipt)) return
        val result = goAsync()
        val app = context.applicationContext
        CoroutineScope(Dispatchers.Main.immediate).launch {
            try {
                val success = runCatching {
                    Delivery.notificationAction(home, receipt, name, reply) {
                        permitted(app, home) && NotificationLedger.current(app, home, receipt) &&
                            SettingsStore(app).read()?.sameDelivery(home) == true
                    }
                }.getOrDefault(false)
                if (!NotificationLedger.current(app, home, receipt)) return@launch
                if (success) {
                    NotificationLedger.remove(app, slot)
                    NotificationLedger.cancel(app, slot)
                } else Toast.makeText(app, R.string.notification_action_failed, Toast.LENGTH_SHORT).show()
            } finally {
                inFlight.remove(receipt)
                result?.finish()
            }
        }
    }

    companion object {
        private const val RESPONSE = "com.smartqasa.view.RESPOND"
        private const val DISMISS = "com.smartqasa.view.DISMISS"
        private const val REPLY = "reply_text"
        private val inFlight = mutableSetOf<String>()

        private fun permitted(context: Context, home: Configuration, action: Boolean = true): Boolean {
            val options = AlertOptions(context)
            return home.deliveryEnabled && options.permitted() && options.enabled(home, "messages") &&
                (!action || options.enabled(home, "actions"))
        }

        private fun intent(context: Context, receipt: String, index: Int) =
            Intent(context, NotificationResponse::class.java)
                .setData(Uri.fromParts("view-notice", "$receipt:$index", null))
                .putExtra("receipt", receipt)

        fun dismiss(context: Context, receipt: String, report: Boolean): PendingIntent = PendingIntent.getBroadcast(
            context, 0, intent(context, receipt, -1).setAction(DISMISS).putExtra("report", report),
            PendingIntent.FLAG_IMMUTABLE)

        fun button(context: Context, home: Configuration, receipt: String, index: Int,
            fields: JSONObject): Notification.Action? {
            val name = (fields.opt("action") as? String)?.takeIf { it.length in 1..128 } ?: return null
            val label = (fields.opt("title") as? String)?.takeIf { it.isNotBlank() }?.take(100) ?: return null
            val reply = name == "REPLY" || fields.optString("behavior") == "textInput"
            val unlock = fields.optBoolean("authenticationRequired")
            val target = if (name == "URI") {
                // Never fall back to an external browser or to an unauthenticated deep link.
                if (reply || unlock && Build.VERSION.SDK_INT < 31) return null
                NotificationNavigation.pending(context, home, fields.optString("uri"), "$receipt:$index")
                    ?: return null
            } else {
                val flags = when {
                    !reply -> PendingIntent.FLAG_IMMUTABLE
                    Build.VERSION.SDK_INT >= 31 -> PendingIntent.FLAG_MUTABLE
                    else -> 0
                }
                val target = intent(context, receipt, index).setAction(RESPONSE)
                    .putExtra("name", name).putExtra("unlock", unlock).putExtra("reply", reply)
                PendingIntent.getBroadcast(context, 0, target, flags)
            }
            val builder = Notification.Action.Builder(null, label, target)
            if (unlock && Build.VERSION.SDK_INT >= 31) builder.setAuthenticationRequired(true)
            if (reply) builder.addRemoteInput(RemoteInput.Builder(REPLY)
                .setLabel(fields.optString("textInputPlaceholder").ifBlank { label }.take(100))
                .setAllowFreeFormInput(true).build())
            return builder.build()
        }
    }
}
