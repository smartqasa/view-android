package com.smartqasa.view.connection

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import com.smartqasa.view.core.HomeNetwork

/** Used only in the foreground. An unreadable SSID never matches a trusted network. */
@Suppress("DEPRECATION")
fun Context.currentNetwork(): String? {
    val manager = getSystemService(ConnectivityManager::class.java)
    val caps = manager.getNetworkCapabilities(manager.activeNetwork) ?: return null
    if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return HomeNetwork.VPN
    if (caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) return HomeNetwork.ETHERNET
    if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
        checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED
    ) return null
    val ssid = runCatching {
        applicationContext.getSystemService(WifiManager::class.java).connectionInfo.ssid
    }.getOrNull()
    return HomeNetwork.wifi(ssid?.removeSurrounding("\""))
}
