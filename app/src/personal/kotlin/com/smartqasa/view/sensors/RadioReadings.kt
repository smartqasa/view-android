package com.smartqasa.view.sensors

import android.annotation.SuppressLint
import android.content.Context
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.TetheringInterface
import android.net.TetheringManager
import android.net.TrafficStats
import android.net.wifi.WifiManager
import android.os.Build
import android.provider.Settings
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import androidx.annotation.RequiresApi
import com.smartqasa.view.core.HomeNetwork
import kotlinx.coroutines.CompletableDeferred
import java.net.Inet4Address
import java.net.Inet6Address

/** Read the selected network state only. No SIM identifiers, contacts or telephone numbers. */
@Suppress("DEPRECATION")
internal class RadioReadings(private val context: Context) {
    private val manager by lazy { context.getSystemService(ConnectivityManager::class.java) }
    private val active by lazy { manager.activeNetwork }
    private val network by lazy { active?.let { manager.getNetworkCapabilities(it) } }
    private val addresses by lazy { active?.let { manager.getLinkProperties(it) }?.linkAddresses.orEmpty()
        .map { it.address }.filterNot { it.isLoopbackAddress || it.isAnyLocalAddress } }
    private val wifi by lazy {
        if (network?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true)
            context.applicationContext.getSystemService(WifiManager::class.java).connectionInfo
        else null
    }
    private val modem by lazy { context.getSystemService(TelephonyManager::class.java) }
    private val subscriptions by lazy { context.getSystemService(SubscriptionManager::class.java) }

    @SuppressLint("MissingPermission") // DeviceSensors checks the individual row before and after reading.
    suspend fun value(key: String): Any? = when (key) {
        "phone_wifi_connection" -> wifi?.ssid?.removeSurrounding("\"")?.takeIf { HomeNetwork.wifi(it) != null }
        "phone_wifi_bssid" -> wifi?.bssid?.takeUnless { it == "02:00:00:00:00:00" || it == "00:00:00:00:00:00" }
        "phone_wifi_ip_address" -> if (network?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true)
            addresses.filterIsInstance<Inet4Address>().firstOrNull()?.hostAddress else null
        "phone_ipv6_addresses" -> addresses.filterIsInstance<Inet6Address>()
            .mapNotNull { it.hostAddress?.substringBefore('%') }.distinct().take(5).joinToString(", ")
        "phone_network_type" -> when {
            active == null -> "none"
            network?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true -> "vpn"
            network?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true -> "wifi"
            network?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true -> "ethernet"
            network?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true -> "cellular"
            network?.hasTransport(NetworkCapabilities.TRANSPORT_BLUETOOTH) == true -> "bluetooth"
            network?.hasTransport(NetworkCapabilities.TRANSPORT_USB) == true -> "usb"
            network?.hasTransport(NetworkCapabilities.TRANSPORT_SATELLITE) == true -> "satellite"
            else -> "other"
        }
        "phone_hotspot_state" -> if (Build.VERSION.SDK_INT >= 36) hotspot() else {
            // Some earlier OS builds publish a sticky system snapshot. Absence is not "off".
            val state = context.registerReceiver(null, IntentFilter("android.net.wifi.WIFI_AP_STATE_CHANGED"))
            when (state?.getIntExtra("wifi_state", -1)) {
                11 -> false
                13 -> true
                else -> null
            }
        }
        "phone_total_rx_gb" -> gigabytes(TrafficStats.getTotalRxBytes())
        "phone_total_tx_gb" -> gigabytes(TrafficStats.getTotalTxBytes())
        "phone_mobile_rx_gb" -> gigabytes(TrafficStats.getMobileRxBytes())
        "phone_mobile_tx_gb" -> gigabytes(TrafficStats.getMobileTxBytes())
        else -> if (context.packageManager.hasSystemFeature(PackageManager.FEATURE_TELEPHONY)) cellular(key) else null
    }

    @RequiresApi(36)
    private suspend fun hotspot(): Boolean {
        val tethering = context.getSystemService(TetheringManager::class.java)
        val result = CompletableDeferred<Boolean>()
        val callback = object : TetheringManager.TetheringEventCallback {
            override fun onTetheredInterfacesChanged(interfaces: Set<TetheringInterface>) {
                result.complete(interfaces.any { it.type == TetheringManager.TETHERING_WIFI })
            }
        }
        tethering.registerTetheringEventCallback(context.mainExecutor, callback)
        return try { result.await() } finally { tethering.unregisterTetheringEventCallback(callback) }
    }

    @SuppressLint("MissingPermission")
    private fun cellular(key: String): Any? {
        when (key) {
            "phone_phone_state" -> return when (modem.callState) {
                TelephonyManager.CALL_STATE_IDLE -> "idle"
                TelephonyManager.CALL_STATE_RINGING -> "ringing"
                TelephonyManager.CALL_STATE_OFFHOOK -> "offhook"
                else -> null
            }
            "phone_mobile_data" -> return modem.isDataEnabled
            "phone_mobile_data_roaming" -> return if (Build.VERSION.SDK_INT >= 29) modem.isDataRoamingEnabled
                else Settings.Global.getInt(context.contentResolver, Settings.Global.DATA_ROAMING) == 1
        }
        val slot = when (key.last()) {
            '1' -> 0
            '2' -> 1
            else -> return null
        }
        val subscription = subscriptions.getActiveSubscriptionInfoForSimSlotIndex(slot) ?: return null
        val sim = modem.createForSubscriptionId(subscription.subscriptionId)
        return when {
            key.startsWith("phone_sim_") -> subscription.carrierName?.toString()
            key.startsWith("phone_data_network_type_") -> networkName(sim.dataNetworkType)
            key.startsWith("phone_signal_strength_") && Build.VERSION.SDK_INT >= 29 ->
                sim.signalStrength?.cellSignalStrengths?.firstOrNull { it.dbm in -200..0 }?.dbm
            else -> null
        }
    }

    companion object {
        internal fun networkName(type: Int): String? = when (type) {
            TelephonyManager.NETWORK_TYPE_NR -> "5G NR"
            TelephonyManager.NETWORK_TYPE_LTE -> "LTE"
            TelephonyManager.NETWORK_TYPE_IWLAN -> "IWLAN"
            TelephonyManager.NETWORK_TYPE_GSM -> "GSM"
            TelephonyManager.NETWORK_TYPE_UMTS -> "UMTS"
            TelephonyManager.NETWORK_TYPE_HSPA -> "HSPA"
            TelephonyManager.NETWORK_TYPE_HSPAP -> "HSPA+"
            TelephonyManager.NETWORK_TYPE_HSDPA -> "HSDPA"
            TelephonyManager.NETWORK_TYPE_HSUPA -> "HSUPA"
            TelephonyManager.NETWORK_TYPE_TD_SCDMA -> "TD-SCDMA"
            TelephonyManager.NETWORK_TYPE_GPRS -> "GPRS"
            TelephonyManager.NETWORK_TYPE_EDGE -> "EDGE"
            TelephonyManager.NETWORK_TYPE_EHRPD -> "eHRPD"
            TelephonyManager.NETWORK_TYPE_EVDO_0 -> "EVDO 0"
            TelephonyManager.NETWORK_TYPE_EVDO_A -> "EVDO A"
            TelephonyManager.NETWORK_TYPE_EVDO_B -> "EVDO B"
            TelephonyManager.NETWORK_TYPE_CDMA -> "CDMA"
            TelephonyManager.NETWORK_TYPE_1xRTT -> "1xRTT"
            TelephonyManager.NETWORK_TYPE_IDEN -> "iDEN"
            else -> null
        }
    }
}
