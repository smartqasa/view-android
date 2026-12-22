package com.smartqasa.view.sensors

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.content.Context
import android.os.Build
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap

/** A one-shot count only. Never report device identifiers or request pairing. */
@SuppressLint("MissingPermission") // Selected rows are checked by DeviceSensors before and after sampling.
internal object BluetoothReadings {
    suspend fun value(context: Context, key: String): Any? {
        val manager = context.getSystemService(BluetoothManager::class.java) ?: return null
        val adapter = manager.adapter ?: return null
        return when (key) {
            "phone_bluetooth_state" -> adapter.isEnabled
            "phone_bluetooth_connection" -> connections(context, manager, adapter)
            "phone_beacon_monitor" -> beacons(adapter)
            "phone_ble_transmitter" -> transmitterStatus(
                adapter.isMultipleAdvertisementSupported || adapter.isLeExtendedAdvertisingSupported)
            else -> null
        }
    }

    /** View does not advertise. This is its own state, not the radio state of any other app. */
    internal fun transmitterStatus(supported: Boolean): Boolean? = if (supported) false else null

    private suspend fun connections(context: Context, manager: BluetoothManager, adapter: BluetoothAdapter): Int? {
        if (!adapter.isEnabled) return 0
        val devices = manager.getConnectedDevices(BluetoothProfile.GATT).toMutableSet()
        devices.addAll(manager.getConnectedDevices(BluetoothProfile.GATT_SERVER))
        val profiles = buildList {
            add(BluetoothProfile.HEADSET)
            add(BluetoothProfile.A2DP)
            if (Build.VERSION.SDK_INT >= 29) add(BluetoothProfile.HEARING_AID)
            if (Build.VERSION.SDK_INT >= 33) add(BluetoothProfile.LE_AUDIO)
        }
        for (profile in profiles) {
            if (adapter.getProfileConnectionState(profile) != BluetoothAdapter.STATE_CONNECTED) continue
            val pending = CompletableDeferred<List<BluetoothDevice>?>()
            val listener = object : BluetoothProfile.ServiceListener {
                override fun onServiceConnected(type: Int, proxy: BluetoothProfile) {
                    try {
                        if (pending.isActive) pending.complete(proxy.connectedDevices)
                    } catch (_: RuntimeException) {
                        pending.complete(null)
                    } finally {
                        runCatching { adapter.closeProfileProxy(type, proxy) }
                    }
                }
                override fun onServiceDisconnected(type: Int) { pending.complete(null) }
            }
            if (!adapter.getProfileProxy(context.applicationContext, listener, profile)) return null
            try { devices.addAll(pending.await() ?: return null) } finally { pending.cancel() }
        }
        return devices.size
    }

    private suspend fun beacons(adapter: BluetoothAdapter): Int? {
        val scanner = adapter.bluetoothLeScanner ?: return null
        val failed = CompletableDeferred<Boolean>()
        val detected = ConcurrentHashMap.newKeySet<Int>()
        val callback = object : ScanCallback() {
            override fun onScanFailed(errorCode: Int) { failed.complete(true) }
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val packet = result.scanRecord?.getManufacturerSpecificData(0x004c) ?: return
                beaconHash(packet)?.let { detected.add(it) }
            }
        }
        scanner.startScan(callback)
        try {
            return if (withTimeoutOrNull(1200) { failed.await() } == true) null else detected.size
        } finally {
            scanner.stopScan(callback)
        }
    }

    /** iBeacon UUID, major and minor. Ignore the variable transmit power. */
    internal fun beaconHash(packet: ByteArray): Int? {
        if (packet.size < 23 || packet[0].toInt() != 2 || packet[1].toInt() != 21) return null
        return packet.copyOfRange(2, 22).contentHashCode()
    }
}
