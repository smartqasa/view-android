package com.smartqasa.view.connection

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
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

/** Background Wi-Fi checks require background permission, including for a local alert connection. */
internal class HomeRoutes(
    context: Context,
    lifecycle: Lifecycle? = null,
    private val backgroundLocation: Boolean = false,
    private val network: (Boolean) -> String? = context.applicationContext::currentNetwork,
) : DefaultLifecycleObserver {
    val app: Context = context.applicationContext
    val activeNetwork: Network? get() = app.getSystemService(ConnectivityManager::class.java).activeNetwork
    @Volatile private var visible = lifecycle != null

    init { lifecycle?.addObserver(this) }
    override fun onStart(owner: LifecycleOwner) { visible = true }
    override fun onStop(owner: LifecycleOwner) { visible = false }
    override fun onDestroy(owner: LifecycleOwner) { visible = false }

    fun forSetup(): String? = if (visible) network(true) else null

    fun currentFor(policy: String?): String? = when {
        // Preserve existing subnet-specific approvals. New choices use the transport.
        HomeNetwork.isWired(policy) -> app.networkIdentifier(readWifi = false, wiredDetails = true)
        policy == HomeNetwork.ETHERNET || policy == HomeNetwork.VPN -> network(false)
        policy?.startsWith(HomeNetwork.WIFI) == true && (visible || backgroundLocation &&
            app.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED &&
            com.smartqasa.view.mobile.LocationSharing.background(app)) -> network(true)
        else -> null
    }

    fun check(saved: Configuration, site: Dashboard, push: Boolean = false) {
        if (resolve(saved, push)?.origin != site.origin) throw ConnectionFailure(Problem.NETWORK)
        if (site.local && !app.canReachLocalHomes()) throw ConnectionFailure(Problem.PERMISSION)
    }

    fun checkSecureControl(saved: Configuration, site: Dashboard, legacyServer: Boolean) {
        if (site.usesHttp || saved.appRoute(currentFor(saved.network), legacyServer)?.origin != site.origin)
            throw ConnectionFailure(Problem.NETWORK)
        if (site.local && !app.canReachLocalHomes()) throw ConnectionFailure(Problem.PERMISSION)
    }

    fun checkLookup(saved: Configuration, site: Dashboard) {
        if (!saved.canFindInternal || currentFor(saved.network) != saved.network) throw ConnectionFailure(Problem.NETWORK)
        if (site.local && !app.canReachLocalHomes()) throw ConnectionFailure(Problem.PERMISSION)
    }

    fun resolve(saved: Configuration?, push: Boolean = false): Dashboard? {
        if (saved == null) return null
        val current = currentFor(saved.network)
        return if (push) saved.deliveryRoute(current) else saved.route(current)
    }
}

/** The initial login has no saved security level. Limit that approval to the confirmed
 * server and Android network through registration. Never persist it as a dashboard rule. */
internal class LoginRoute(
    private val routes: HomeRoutes,
    private val home: Dashboard,
    private val existing: Configuration?,
    private val setupNetwork: Network?,
) {
    fun resolve(): Dashboard? = when {
        existing != null -> routes.resolve(existing)
        !home.usesHttp -> home
        home.local && setupNetwork != null && setupNetwork == routes.activeNetwork -> home
        else -> null
    }

    fun check(site: Dashboard) {
        if (resolve()?.origin != site.origin) throw ConnectionFailure(Problem.NETWORK)
        if (site.local && !routes.app.canReachLocalHomes()) throw ConnectionFailure(Problem.PERMISSION)
    }
}

private fun Context.currentNetwork(readWifi: Boolean) = networkIdentifier(readWifi, wiredDetails = false)

/** An unreadable SSID never matches a trusted network. */
@Suppress("DEPRECATION")
private fun Context.networkIdentifier(readWifi: Boolean, wiredDetails: Boolean): String? {
    val manager = getSystemService(ConnectivityManager::class.java)
    val active = manager.activeNetwork ?: return null
    val caps = manager.getNetworkCapabilities(active) ?: return null
    if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return HomeNetwork.VPN
    if (caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) {
        if (!wiredDetails) return HomeNetwork.ETHERNET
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
