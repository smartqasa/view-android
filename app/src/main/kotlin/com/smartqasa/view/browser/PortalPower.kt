package com.smartqasa.view.browser

import android.webkit.WebView
import com.smartqasa.view.Configuration
import com.smartqasa.view.Product
import com.smartqasa.view.R
import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.core.HomeNetwork
import com.smartqasa.view.kiosk.TabletBattery
import org.json.JSONObject

/** A one-way snapshot inside the current Portal document. No native JS object or commands. */
internal class PortalPower(
    private val view: WebView,
    private val site: Dashboard,
    private val battery: () -> TabletBattery?,
    private val permitted: () -> Boolean,
) {
    private val publish by lazy {
        view.resources.openRawResource(R.raw.view_power).bufferedReader().use { it.readText().trim() }
    }
    private var connected = false
    private var sent: TabletBattery? = null

    fun panel(ready: Boolean, present: Boolean) {
        connected = ready
        if (!present) sent = null
        changed()
    }

    fun changed() {
        val value = battery()
        val percent = value?.percent
        if (!connected || percent == null || percent !in 0..100 || !onPortal(site, view.url) || !permitted()) {
            clear()
            return
        }
        if (sent?.percent == percent && sent?.plugged == value.plugged) return
        // Recheck the origin and signed-in panel inside the renderer too. Navigation
        // may have overtaken the main-thread URL check by the time JS executes.
        val origin = JSONObject.quote(site.origin)
        view.evaluateJavascript("($publish)($origin,$percent,${value.plugged})", null)
        sent = value
    }

    fun stop() {
        connected = false
        clear()
    }

    private fun clear() {
        if (sent == null) return
        sent = null
        view.evaluateJavascript("($publish)(${JSONObject.quote(site.origin)},null,null)", null)
    }

    companion object {
        fun onPortal(site: Dashboard, url: String?): Boolean {
            val current = Dashboard.parse(url.orEmpty()) ?: return false
            return current.origin == site.origin &&
                current.path.substringBefore('?').substringBefore('#').substringAfter('/').substringBefore('/') == "smartqasa-portal"
        }

        fun approved(home: Configuration, site: Dashboard, network: String?) =
            Product.kiosk && home.display.kiosk && !home.credential.isNullOrEmpty() &&
                home.route(network)?.origin == site.origin &&
                (!site.usesHttp || site.local && HomeNetwork.trusted(home.network) && home.network == network)
    }
}
