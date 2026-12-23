package com.smartqasa.view.mobile

import android.Manifest.permission
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import com.smartqasa.view.Configuration
import com.smartqasa.view.ExtraPhoneSensors
import com.smartqasa.view.PhoneSensorChoices

/** Hints only. The sampler reads Android again and rechecks sharing before delivery. */
internal class SensorRadios(private val app: Context, home: Configuration, private val wake: (String) -> Unit) :
    AutoCloseable {
    private var closed = false
    private val network: AutoCloseable?
    private val bluetooth: AutoCloseable?
    val wifi: Boolean

    init {
        val selected = home.phoneSensors.filterTo(mutableSetOf()) { key ->
            (key.startsWith("phone_wifi_") || key.startsWith("phone_bluetooth_") ||
                key == "phone_network_type" || key == "phone_ipv6_addresses") &&
                (home.secureHome || !PhoneSensorChoices.needsEncryption(key)) &&
                (key in PhoneSensorChoices.keys || ExtraPhoneSensors.backgroundAllowed(app, key))
        }
        wifi = selected.any { it.startsWith("phone_wifi_") } && granted(permission.ACCESS_WIFI_STATE)
        val connectivity = "phone_network_type" in selected || "phone_ipv6_addresses" in selected
        val link = selected.any { it.startsWith("phone_wifi_") && it != "phone_wifi_enabled" }
        network = if ((connectivity || link) && granted(permission.ACCESS_NETWORK_STATE))
            runCatching { observeNetwork(if (connectivity) "connectivity" else "wifi") }.getOrNull() else null
        val devices = "phone_bluetooth_connection" in selected
        bluetooth = if (devices || "phone_bluetooth_state" in selected)
            runCatching { observeBluetooth(devices) }.getOrNull() else null
    }

    private fun granted(name: String) = app.checkSelfPermission(name) == PackageManager.PERMISSION_GRANTED

    private fun observeNetwork(reason: String): AutoCloseable {
        val manager = app.getSystemService(ConnectivityManager::class.java)
        val callback = object : ConnectivityManager.NetworkCallback() {
            // Registration normally replays the current network. Wait for a real change.
            private var active = manager.activeNetwork
            override fun onAvailable(network: Network) {
                if (closed || network == active) return
                active = network
                wake(reason)
            }
            override fun onLost(network: Network) {
                if (closed || network != active) return
                active = null
                wake(reason)
            }
        }
        manager.registerDefaultNetworkCallback(callback, Handler(Looper.getMainLooper()))
        return AutoCloseable { manager.unregisterNetworkCallback(callback) }
    }

    private fun observeBluetooth(devices: Boolean): AutoCloseable? {
        val required = if (Build.VERSION.SDK_INT >= 31) permission.BLUETOOTH_CONNECT else permission.BLUETOOTH
        if (!granted(required)) return null
        val filter = IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED).apply {
            if (devices) {
                addAction(BluetoothAdapter.ACTION_CONNECTION_STATE_CHANGED)
                addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
                addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
            }
        }
        // Bluetooth runs outside the system UID. Keep this exported receiver separate
        // and permission-gated. Never deserialize BluetoothDevice or read device IDs.
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                val action = intent.action ?: return
                if (!closed && !isInitialStickyBroadcast && filter.hasAction(action) &&
                    granted(required)) wake("bluetooth")
            }
        }
        ContextCompat.registerReceiver(app, receiver, filter, required, null, ContextCompat.RECEIVER_EXPORTED)
        return AutoCloseable { app.unregisterReceiver(receiver) }
    }

    override fun close() {
        closed = true
        runCatching { network?.close() }
        runCatching { bluetooth?.close() }
    }
}
