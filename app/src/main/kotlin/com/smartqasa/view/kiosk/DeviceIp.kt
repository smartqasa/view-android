package com.smartqasa.view.kiosk

import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.os.Handler
import android.os.Looper
import android.widget.TextView
import androidx.core.view.doOnAttach
import androidx.core.view.doOnDetach
import androidx.core.view.isVisible
import com.smartqasa.view.R
import java.net.Inet4Address

/** Show only an address assigned to this device on the current default network. */
internal fun TextView.showDeviceIp() {
    fun render(links: LinkProperties?) {
        val address = links?.linkAddresses.orEmpty().asSequence().map { it.address }
            .filterNot { it.isAnyLocalAddress || it.isLoopbackAddress || it.isLinkLocalAddress || it.isMulticastAddress }
            .minByOrNull { if (it is Inet4Address) 0 else 1 }
            ?.hostAddress?.substringBefore('%')
        text = address?.let { context.getString(R.string.device_ip, it) }
        isVisible = address != null
    }

    isVisible = false
    doOnAttach {
        val manager = context.getSystemService(ConnectivityManager::class.java)
        var active: Network? = null
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                if (network != active) {
                    active = network
                    render(null)
                }
            }

            override fun onLinkPropertiesChanged(network: Network, properties: LinkProperties) {
                if (network == active) render(properties)
            }

            override fun onLost(network: Network) {
                if (network == active) {
                    active = null
                    render(null)
                }
            }
        }
        try {
            manager.registerDefaultNetworkCallback(callback, Handler(Looper.getMainLooper()))
            doOnDetach {
                manager.unregisterNetworkCallback(callback)
                active = null
                render(null)
            }
            active = manager.activeNetwork
            render(active?.let(manager::getLinkProperties))
        } catch (_: RuntimeException) {
            // A restricted or unavailable connectivity service must not block settings.
            render(null)
        }
    }
}
