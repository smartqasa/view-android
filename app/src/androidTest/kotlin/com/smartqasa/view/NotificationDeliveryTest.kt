package com.smartqasa.view

import android.app.Notification
import android.app.NotificationManager
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.core.DisplayMode
import com.smartqasa.view.mobile.AlertOptions
import com.smartqasa.view.mobile.HomeNotifications
import com.smartqasa.view.mobile.NotificationLedger
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Empty emulator profile only. Does not register, use a real home or access a network. */
class NotificationDeliveryTest {
    @Test fun realAndroidPostsGroupsReplacesAndClearsOnlyTheRequestedAlert() {
        val runner = InstrumentationRegistry.getInstrumentation()
        val context = runner.targetContext
        val options = AlertOptions(context)
        assumeTrue(SettingsStore(context).unconfigured && options.permitted() &&
            context.getSharedPreferences("alerts", 0).all.isEmpty())
        val manager = context.getSystemService(NotificationManager::class.java)
        val home = Configuration(checkNotNull(Dashboard.forSetup("https://demo.invalid")),
            DisplayMode(kiosk = Product.kiosk), "fixture", installId = "example")
        val channel = "View notification test"
        val first = NotificationLedger.tagged(home, "first")
        val second = NotificationLedger.tagged(home, "second")
        fun sent(message: String, tag: String, id: Char, status: String = "posted") {
            val data = JSONObject().put("tag", tag)
            if (status == "posted") data.put("group", "test").put("channel", channel)
                .put("importance", "low").put("clickAction", "/lovelace/demo")
                .put("actions", JSONArray().put(JSONObject().put("action", "REPLY").put("title", "Reply")))
            val event = JSONObject().put("kind", "notification").put("hass_confirm_id", id.toString().repeat(32))
                .put("message", message).put("data", data)
            var result: String? = null
            runner.runOnMainSync { result = HomeNotifications.receive(context, home, event) }
            assertEquals(status, result)
        }
        fun await(condition: () -> Boolean) {
            repeat(80) {
                if (condition()) return
                SystemClock.sleep(50)
            }
            assertTrue(condition())
        }
        val channelId = "view.alert." + NotificationLedger.key(home, channel)
        try {
            runner.runOnMainSync { options.set(home, "messages", true) }
            sent("First message", "first", 'a')
            await { manager.activeNotifications.any { it.tag == first } }
            sent("Second message", "second", 'b')
            await { manager.activeNotifications.any { it.tag == second } &&
                manager.activeNotifications.any { it.notification.flags and Notification.FLAG_GROUP_SUMMARY != 0 } }
            sent("Updated message", "first", 'c')
            await { manager.activeNotifications.singleOrNull { it.tag == first }?.notification?.let {
                it.extras.getCharSequence(Notification.EXTRA_TEXT).toString() == "Updated message" &&
                    it.actions.single().remoteInputs.single().resultKey == "reply_text"
            } == true }
            sent("clear_notification", "first", 'd', "cleared")
            await { manager.activeNotifications.none { it.tag == first } }
            assertTrue(manager.activeNotifications.any { it.tag == second })
            sent("clear_notification", "second", 'e', "cleared")
            await { manager.activeNotifications.none { it.notification.channelId == channelId } }
        } finally {
            runner.runOnMainSync { options.clear() }
            manager.deleteNotificationChannel(channelId)
        }
    }
}
