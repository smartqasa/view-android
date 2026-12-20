package com.smartqasa.view.connection

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import com.smartqasa.view.Configuration
import com.smartqasa.view.browser.Problem
import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.core.HomeNetwork
import com.smartqasa.view.discovery.canReachLocalHomes
import java.net.Inet4Address

/** A service has no screen lifecycle and can never read the Wi-Fi name. */
internal class HomeRoutes(
    context: Context,
    lifecycle: Lifecycle? = null,
    private val network: (Boolean) -> String? = context.applicationContext::currentNetwork,
) : DefaultLifecycleObserver {
    val app: Context = context.applicationContext
    @Volatile private var visible = lifecycle != null

    init { lifecycle?.addObserver(this) }
    override fun onStart(owner: LifecycleOwner) { visible = true }
    override fun onStop(owner: LifecycleOwner) { visible = false }
    override fun onDestroy(owner: LifecycleOwner) { visible = false }

    fun forSetup(): String? = if (visible) network(true) else null

    fun currentFor(policy: String?): String? = when {
        policy == HomeNetwork.ETHERNET -> network(false)?.let { if (HomeNetwork.isWired(it)) policy else it }
        policy == HomeNetwork.VPN || HomeNetwork.isWired(policy) -> network(false)
        policy?.startsWith(HomeNetwork.WIFI) == true && visible -> network(true)
        else -> null
    }

    fun check(saved: Configuration, site: Dashboard, push: Boolean = false) {
        if (resolve(saved, push)?.origin != site.origin) throw ConnectionFailure(Problem.NETWORK)
        if (site.local && !app.canReachLocalHomes()) throw ConnectionFailure(Problem.PERMISSION)
    }

    fun resolve(saved: Configuration?, push: Boolean = false): Dashboard? {
        if (saved == null) return null
        val current = currentFor(saved.network)
        return if (push) saved.controlRoute(current) else saved.route(current)
    }
}

/** An unreadable SSID never matches a trusted network. */
@Suppress("DEPRECATION")
private fun Context.currentNetwork(readWifi: Boolean): String? {
    val manager = getSystemService(ConnectivityManager::class.java)
    val active = manager.activeNetwork ?: return null
    val caps = manager.getNetworkCapabilities(active) ?: return null
    if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return HomeNetwork.VPN
    if (caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) {
        val routes = manager.getLinkProperties(active)?.routes ?: return null
        val subnet = routes.firstOrNull {
            !it.isDefaultRoute && it.gateway?.isAnyLocalAddress != false && it.destination.address is Inet4Address
        }?.destination ?: return null
        val gateway = routes.firstOrNull { it.isDefaultRoute && it.gateway is Inet4Address }?.gateway
        return HomeNetwork.wired(subnet.toString(), gateway?.hostAddress).takeIf { manager.activeNetwork == active }
    }
    if (!readWifi || !caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
        checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED
    ) return null
    val ssid = runCatching {
        applicationContext.getSystemService(WifiManager::class.java).connectionInfo.ssid
    }.getOrNull()
    return HomeNetwork.wifi(ssid?.removeSurrounding("\"")).takeIf { manager.activeNetwork == active }
}
