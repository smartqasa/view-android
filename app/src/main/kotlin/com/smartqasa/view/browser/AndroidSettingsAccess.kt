package com.smartqasa.view.browser

import android.webkit.WebView
import com.smartqasa.view.core.Dashboard
import org.json.JSONObject

/** Query once for display and again on tap. Only a boolean leaves the HA document. */
internal fun readAndroidSettingsAccess(
    page: WebView,
    home: Dashboard,
    current: () -> Boolean,
    reply: (Boolean) -> Unit,
) {
    val source = page.url ?: return reply(false)
    val address = Dashboard.parse(source) ?: return reply(false)
    if (address.origin != home.origin || address.path.startsWith("/auth", ignoreCase = true) || !current())
        return reply(false)
    page.evaluateJavascript("""(() => {
        if (window !== window.top || document.hidden || location.origin !== new URL(${JSONObject.quote(home.origin)}).origin)
            return false;
        const h = document.querySelector("home-assistant")?.hass;
        if (h?.connected !== true || h.connection?.connected !== true || !h.user?.id) return false;
        return h.user.is_admin === true || h.states?.["binary_sensor.smartqasa_portal_admin_mode"]?.state === "on";
    })()""") { value ->
        reply(value == "true" && current() && page.url == source)
    }
}
