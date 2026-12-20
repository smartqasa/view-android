package com.smartqasa.view.discovery

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.Handler
import android.os.Looper
import com.smartqasa.view.core.NearbyHome
import java.net.Inet4Address

/** One bounded, foreground search. Older Android NSD implementations resolve one name at a time. */
class HomeSearch(
    context: Context,
    private val update: (List<NearbyHome>) -> Unit,
    private val finished: (failed: Boolean) -> Unit,
) : NsdManager.DiscoveryListener {
    private val manager = context.applicationContext.getSystemService(NsdManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private val pending = ArrayDeque<NsdServiceInfo>()
    private val names = mutableSetOf<String>()
    private val results = linkedMapOf<String, NearbyHome>()
    private var resolving = false
    private var active = false

    fun start() {
        active = true
        main.postDelayed({ finish(false) }, 5_000)
        try {
            manager.discoverServices("_home-assistant._tcp", NsdManager.PROTOCOL_DNS_SD, this)
        } catch (_: RuntimeException) {
            finish(true)
        }
    }

    fun stop() {
        if (!active) return
        active = false
        main.removeCallbacksAndMessages(null)
        // Android may already have disposed of a failed registration.
        runCatching { manager.stopServiceDiscovery(this) }
    }

    private fun finish(failed: Boolean) {
        if (!active) return
        stop()
        finished(failed)
    }

    override fun onDiscoveryStarted(type: String) = Unit
    override fun onDiscoveryStopped(type: String) = Unit
    override fun onStopDiscoveryFailed(type: String, error: Int) = Unit

    override fun onStartDiscoveryFailed(type: String, error: Int) {
        main.post { finish(true) }
    }

    override fun onServiceFound(service: NsdServiceInfo) {
        main.post {
            if (active && names.size < 24 && names.add(service.serviceName)) {
                pending.addLast(service)
                next()
            }
        }
    }

    override fun onServiceLost(service: NsdServiceInfo) {
        main.post {
            if (!active) return@post
            names.remove(service.serviceName)
            pending.removeAll { it.serviceName == service.serviceName }
            results.remove(service.serviceName)
            publish()
        }
    }

    @Suppress("DEPRECATION") // One-shot resolution also works on API 26–33.
    private fun next() {
        if (!active || resolving) return
        val service = pending.removeFirstOrNull() ?: return
        resolving = true
        try {
            manager.resolveService(service, object : NsdManager.ResolveListener {
                override fun onResolveFailed(info: NsdServiceInfo, error: Int) = complete(null)
                override fun onServiceResolved(info: NsdServiceInfo) = complete(info)

                private fun complete(info: NsdServiceInfo?) {
                    main.post {
                        if (!active) return@post
                        if (info != null && service.serviceName in names) {
                            val home = info.asHome()
                            if (home != null) {
                                results[service.serviceName] = home
                                publish()
                            }
                        }
                        resolving = false
                        next()
                    }
                }
            })
        } catch (_: RuntimeException) {
            finish(true)
        }
    }

    private fun publish() = update(results.values.distinctBy { it.address })

    @Suppress("DEPRECATION")
    private fun NsdServiceInfo.asHome(): NearbyHome? {
        val addresses = if (Build.VERSION.SDK_INT >= 34) hostAddresses else listOfNotNull(host)
        val ip = addresses.firstOrNull { it is Inet4Address && it.isSiteLocalAddress } ?: return null
        val internal = attributes["internal_url"]?.toString(Charsets.UTF_8)
        val external = attributes["external_url"]?.toString(Charsets.UTF_8)
        return NearbyHome.fromService(serviceName, ip.hostAddress ?: return null, port, internal, external)
    }
}
