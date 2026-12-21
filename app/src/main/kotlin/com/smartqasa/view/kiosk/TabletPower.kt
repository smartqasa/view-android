package com.smartqasa.view.kiosk

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.view.accessibility.AccessibilityManager
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.smartqasa.view.Product
import com.smartqasa.view.R
import com.smartqasa.view.databinding.LowBatteryBinding
import kotlin.math.roundToInt

/** The battery service's sticky reading also covers an already-low cold start.
 * A plugged tablet can be full, thermally limited or deliberately not charging. */
internal data class TabletBattery(val percent: Int?, val plugged: Boolean, val low: Boolean?) {
    companion object {
        fun read(intent: Intent?, warning: Boolean? = null): TabletBattery? {
            if (intent == null || !intent.getBooleanExtra(BatteryManager.EXTRA_PRESENT, true)) return null
            val plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, -1)
            if (plugged < 0) return null
            val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
            val percent = if (scale > 0 && level in 0..scale) (100.0 * level / scale).roundToInt() else null
            val low = warning ?: if (Build.VERSION.SDK_INT >= 28 && intent.hasExtra(BatteryManager.EXTRA_BATTERY_LOW))
                intent.getBooleanExtra(BatteryManager.EXTRA_BATTERY_LOW, false)
            else percent?.let { it <= 15 }
            return TabletBattery(percent, plugged != 0, low)
        }
    }
}

/** Foreground tablet UI only. No alerts channel, registration or status reporting required. */
internal class TabletPower(
    private val host: AppCompatActivity,
    private val changed: () -> Unit = {},
    private val safe: () -> Boolean,
) {
    var reading: TabletBattery? = null
        private set
    private var dialog: AlertDialog? = null
    private var listening = false
    var warned = false
    private val batteryFilter = IntentFilter(Intent.ACTION_BATTERY_CHANGED)
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (!listening) return
            when (intent.action) {
                Intent.ACTION_BATTERY_LOW -> update(TabletBattery.read(sticky(), true))
                Intent.ACTION_BATTERY_OKAY -> update(TabletBattery.read(sticky(), false))
                Intent.ACTION_POWER_CONNECTED -> {
                    warned = false
                    update(TabletBattery.read(sticky())?.takeIf { it.plugged })
                }
                Intent.ACTION_POWER_DISCONNECTED -> update(TabletBattery.read(sticky()))
                Intent.ACTION_BATTERY_CHANGED -> update(TabletBattery.read(intent))
            }
        }
    }

    private fun sticky() = host.registerReceiver(null, batteryFilter)

    fun start() {
        if (!Product.kiosk || listening) return
        listening = true
        val filter = IntentFilter(batteryFilter).apply {
            addAction(Intent.ACTION_BATTERY_LOW)
            addAction(Intent.ACTION_BATTERY_OKAY)
            addAction(Intent.ACTION_POWER_CONNECTED)
            addAction(Intent.ACTION_POWER_DISCONNECTED)
        }
        update(TabletBattery.read(ContextCompat.registerReceiver(
            host, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)))
    }

    fun stop() {
        if (listening) host.unregisterReceiver(receiver)
        listening = false
        update(null)
    }

    internal fun update(next: TabletBattery?) {
        if (next?.plugged == true || next?.low == false) warned = false
        if (reading != next) {
            reading = next
            changed()
        }
        refresh()
    }

    fun refresh() {
        val sample = reading
        if (!Product.kiosk || sample == null || sample.plugged || sample.low != true || !safe()) {
            dialog?.dismiss()
            dialog = null
            return
        }
        val detail = sample.percent?.let { host.getString(R.string.battery_remaining, it) }
            ?: host.getString(R.string.battery_connect)
        dialog?.takeIf { it.isShowing }?.let {
            it.findViewById<android.widget.TextView>(R.id.batteryDetail)?.text = detail
            return
        }
        if (warned || !host.hasWindowFocus() || host.isFinishing || host.isDestroyed) return
        val ui = LowBatteryBinding.inflate(host.layoutInflater)
        ui.batteryDetail.text = detail
        val prompt = MaterialAlertDialogBuilder(host).setView(ui.root).create()
        ui.dismissBattery.setOnClickListener { prompt.dismiss() }
        val expire = Runnable { prompt.dismiss() }
        prompt.setOnDismissListener {
            ui.root.removeCallbacks(expire)
            if (dialog === prompt) dialog = null
        }
        dialog = prompt
        warned = true
        prompt.show()
        prompt.window?.let { KioskController(it).hideBars() }
        // An unattended tablet must be able to return to its normal idle timer.
        val timeout = if (Build.VERSION.SDK_INT >= 29)
            host.getSystemService(AccessibilityManager::class.java).getRecommendedTimeoutMillis(60_000,
                AccessibilityManager.FLAG_CONTENT_TEXT or AccessibilityManager.FLAG_CONTENT_CONTROLS)
        else 60_000
        ui.root.postDelayed(expire, timeout.toLong())
    }
}
