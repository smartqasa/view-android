package com.smartqasa.view

import android.Manifest.permission
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.wifi.WifiManager
import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.core.DisplayMode
import com.smartqasa.view.mobile.SensorSignals
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetwork
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37])
class SensorRadioEventsTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val home = Configuration(checkNotNull(Dashboard.forSetup("https://home.example.org/portal")),
        DisplayMode(), "sealed", installId = "fixture", reports = true)
    private val signals = SensorSignals()
    private val manager get() = app.getSystemService(ConnectivityManager::class.java)
    private val callbacks get() = shadowOf(manager).networkCallbacks.toSet()
    private val receivers get() = shadowOf(app).registeredReceivers.toSet()

    @Test fun bluetoothWakesOnlySelectedRowsWithCurrentPermission() {
        val selected = home.copy(phoneSensors = setOf("phone_bluetooth_connection"))
        val original = receivers
        shadowOf(app).denyPermissions(permission.BLUETOOTH_CONNECT)
        signals.listen(app, selected).use {
            assertFalse((receivers - original).any { it.intentFilter.hasAction(BluetoothAdapter.ACTION_STATE_CHANGED) })
        }
        shadowOf(app).grantPermissions(permission.BLUETOOTH_CONNECT)
        signals.listen(app, selected).use {
            val added = receivers - original
            val acl = added.single { it.intentFilter.hasAction(BluetoothDevice.ACTION_ACL_CONNECTED) }
            assertEquals(permission.BLUETOOTH_CONNECT, acl.broadcastPermission)
            assertTrue(acl.flags and Context.RECEIVER_EXPORTED != 0)
            assertTrue(acl.intentFilter.hasAction(BluetoothAdapter.ACTION_CONNECTION_STATE_CHANGED))
            assertFalse(acl.intentFilter.hasAction(Intent.ACTION_BATTERY_CHANGED))
            val event = Intent(BluetoothDevice.ACTION_ACL_CONNECTED)
            acl.broadcastReceiver.onReceive(app, event)
            assertEquals("bluetooth", signals.take(0))
            shadowOf(app).denyPermissions(permission.BLUETOOTH_CONNECT)
            acl.broadcastReceiver.onReceive(app, event)
            assertNull(signals.take(10_000))
        }
        assertEquals(original, receivers)
    }

    @Test fun wifiRadioAndNetworkChangesAreIndependentAndUnregisteredAfterClosing() {
        shadowOf(app).grantPermissions(permission.ACCESS_WIFI_STATE, permission.ACCESS_NETWORK_STATE)
        val original = receivers
        val initial = callbacks
        signals.listen(app, home.copy(phoneSensors = setOf("phone_wifi_enabled"))).use {
            val wifi = (receivers - original).single { it.intentFilter.hasAction(WifiManager.WIFI_STATE_CHANGED_ACTION) }
            assertTrue(wifi.flags and Context.RECEIVER_NOT_EXPORTED != 0)
            wifi.broadcastReceiver.onReceive(app, Intent(WifiManager.WIFI_STATE_CHANGED_ACTION))
            assertEquals("wifi", signals.take(0))
            assertEquals(initial, callbacks)
        }
        val changed = ShadowNetwork.newInstance(9001)
        val listener = signals.listen(app, home.copy(phoneSensors = setOf("phone_network_type")))
        val callback = (callbacks - initial).single()
        listener.use {
            manager.activeNetwork?.let(callback::onAvailable)
            assertNull(signals.take(10_000))
            callback.onAvailable(changed)
            assertEquals("connectivity", signals.take(10_000))
        }
        callback.onLost(changed)
        assertNull(signals.take(20_000))
        assertEquals(initial, callbacks)
        assertEquals(original, receivers)
    }

    @Test fun pausedSharingAndUnselectedSensorsDoNotWatchRadios() {
        shadowOf(app).grantPermissions(permission.ACCESS_NETWORK_STATE, permission.BLUETOOTH_CONNECT)
        val initial = callbacks
        val original = receivers
        val all = home.copy(phoneSensors = PhoneSensorChoices.allKeys)
        for (saved in listOf(home, all.copy(reports = false))) {
            signals.listen(app, saved).use {
                assertEquals(initial, callbacks)
                for (row in receivers - original) {
                    assertFalse(row.intentFilter.hasAction(BluetoothAdapter.ACTION_STATE_CHANGED))
                    assertFalse(row.intentFilter.hasAction(WifiManager.WIFI_STATE_CHANGED_ACTION))
                }
            }
        }
        assertEquals(original, receivers)
    }
}
