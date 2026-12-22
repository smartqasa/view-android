package com.smartqasa.view

import android.Manifest
import com.smartqasa.view.connection.ConnectionFailure
import com.smartqasa.view.connection.HomeRoutes
import com.smartqasa.view.connection.Session
import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.core.DisplayMode
import com.smartqasa.view.core.HomeNetwork
import com.smartqasa.view.mobile.*
import org.json.JSONObject
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import kotlin.test.*

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37])
class LocalDeliveryTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val local = checkNotNull(Dashboard.forSetup("http://192.168.3.4:8123/dashboard-kitchen"))
    private val external = checkNotNull(Dashboard.forSetup("https://outside.example.org"))
    private val home = "wifi:Home"
    private val old = Configuration(local, DisplayMode(kiosk = true), "session", home, installId = "hook")
    private val approved = old.copy(localAccess = true)
    private fun event(message: String) = JSONObject().put("message", message)
        .put("kind", if (message == "hello") "notification" else "command")

    @Test fun onlySelectedPhoneReadingsAppearInOptionalForegroundStatus() {
        val selected = setOf("phone_wifi_signal", "phone_power_save")
        val saved = Configuration(external, DisplayMode(), "session", installId = "hook",
            reports = true, phoneSensors = selected)
        fun fields(home: Configuration, compatible: Boolean = true) =
            Status.read(app, home, "Dashboard", compatible).fields()
        assertFalse(fields(saved, false).has("phone_sensors"))
        assertFalse(fields(saved.copy(reports = false)).has("phone_sensors"))
        assertFalse(fields(saved.copy(installId = null)).has("phone_sensors"))
        assertFalse(fields(old.copy(reports = true, phoneSensors = selected)).has("phone_sensors"))
        val status = fields(saved)
        assertEquals(!Product.kiosk, status.has("phone_sensors"))
        if (!Product.kiosk) {
            assertEquals(selected, status.getJSONObject("phone_sensors").keys().asSequence().toSet())
            assertFalse(status.has("dashboard_capture") || status.has("view_remote_maintenance"))
            assertFalse(status.has("brightness") || status.has("volume_media"))
            assertEquals(0, fields(saved.copy(phoneSensors = emptySet())).getJSONObject("phone_sensors").length())
        }
    }

    @Test fun legacyAndUnrestrictedConnectionsNeverAuthorizeLocalCommandsOrBackgroundAlerts() {
        val store = SettingsStore(app)
        store.save(old)
        app.getSharedPreferences("view", 0).edit().remove("localAccess").apply()
        val restored = checkNotNull(store.read())
        assertTrue(restored.foregroundTextOnly)
        assertFalse(restored.localAccess)
        assertNull(restored.deliveryRoute(home))
        for (rule in listOf(null, "any", "wifi:", "wifi:<unknown ssid>", HomeNetwork.LESS_SECURE)) {
            val config = Configuration(local, old.display, "session", rule, installId = "hook",
                commands = true, remoteAudio = true, remoteDisplay = true, remoteUpdates = true, localAccess = true)
            assertFalse(config.controlsEnabled || config.localAccess)
            assertFalse(config.wantsDelivery(false, true, true, true))
            assertTrue(config.wantsDelivery(true, false, true, false))
            assertNull(config.deliveryRoute(rule))
            assertNull(config.destination(event("view_maintenance"), true, true, true))
            assertNull(config.destination(event("view_find_phone"), true, true, true))
            assertNull(config.destination(event("hello"), false, true, false))
            assertEquals(Destination.TEXT, config.destination(event("hello"), true, true, false))
        }
        assertFalse(approved.copy(credential = null).deliveryEnabled)
        assertNull(Dashboard.forSetup("http://public.example.org"))
    }

    @Test fun localApprovalIsScopedToTheHomeRegistrationAndNetworkAndNeverNeededForTls() {
        val granted = approved.copy(remoteDisplay = true, remoteUpdates = true)
        val store = SettingsStore(app)
        store.save(granted)
        val live = checkNotNull(store.read())
        assertTrue(live.sameDelivery(granted))
        assertEquals(local.url, live.deliveryRoute(home)?.url)
        assertNull(live.deliveryRoute("wifi:Guest"))
        assertNull(live.deliveryRoute(null))
        assertTrue(live.copy(dashboard = checkNotNull(local.withPath("/other"))).localAccess)
        for (changed in listOf(live.copy(credential = "new"), live.copy(installId = "new"),
            live.copy(network = "wifi:Guest"), live.copy(localAccess = false),
            live.copy(dashboard = checkNotNull(Dashboard.forSetup("http://192.168.3.5"))))) {
            assertFalse(changed.sameDelivery(live))
            assertFalse(changed.localAccess || changed.controlsEnabled || changed.remoteDisplay)
            assertFalse(changed.remoteUpdates)
        }
        for (rule in listOf(home, HomeNetwork.ETHERNET, HomeNetwork.VPN, HomeNetwork.wired("10.0.0.0/24", "10.0.0.1"))) {
            val https = Configuration(external, old.display, "session", rule, installId = "hook",
                commands = true, internalOrigin = local.origin, shareLocation = true)
            val link = Configuration(local, old.display, "session", rule, "https://fixture.ui.nabu.casa",
                "hook", commands = true, shareLocation = true)
            for (config in listOf(https, link)) {
                val remote = config.remote ?: external.origin
                assertEquals(remote, config.deliveryRoute(rule)?.origin)
                val allowed = config.copy(localAccess = true)
                assertEquals(local.origin, allowed.deliveryRoute(rule)?.origin)
                assertEquals(remote, allowed.deliveryRoute(null)?.origin)
                assertEquals(remote, LocationSharing.destination(allowed, rule)?.origin)
                assertEquals(remote, allowed.copy(localAccess = false).deliveryRoute(rule)?.origin)
            }
        }
    }

    @Test fun onlyActiveFeatureGrantsQualifyAndPermissionToReadWifiDoesNotShareLocation() {
        assertFalse(approved.controlsEnabled)
        for ((config, command) in listOf(approved.copy(commands = true) to Command.CLEAR_CACHE,
            approved.copy(remoteDisplay = true) to Command.BRIGHTNESS,
            approved.copy(remoteAudio = true) to Command.VOLUME,
            approved.copy(remoteUpdates = true) to Command.UPDATE_VIEW,
            approved.copy(remoteReboot = true) to Command.REBOOT)) {
            if (!Product.kiosk || !Product.managed && command in setOf(Command.UPDATE_VIEW, Command.REBOOT)) {
                assertFalse(Request(command, "test").allowed(config))
                continue
            }
            assertTrue(config.wantsDelivery(true, false, false, false))
            assertFalse(config.wantsDelivery(false, true, false, false))
            assertTrue(Request(command, "test").allowed(config))
            assertFalse(Request(command, "test").allowed(approved))
            assertNull(config.destination(event("view_maintenance"), false, true, true))
            assertEquals(Destination.CONTROL, config.destination(event("view_maintenance"), true, false, false))
            assertNull(config.destination(event("view_find_phone"), true, true, false))
            assertNull(config.destination(event("view_stop_ring"), true, true, false))
            assertNull(config.destination(event("hello"), true, false, true))
            assertEquals(Destination.ALERT, config.destination(event("view_find_phone"), false, false, true))
            assertEquals(Destination.ALERT, config.destination(event("hello"), false, true, false))
            val alarm = event("command_volume_level").put("data", JSONObject()
                .put("priority", "high").put("ttl", 0).put("media_stream", "alarm_stream").put("command", 100))
            assertNull(config.destination(alarm, true, true, false))
            assertNull(config.destination(alarm, false, false, true))
            assertFalse(LocationSharing.enabled(config))
        }
        assertNull(approved.destination(event("view_maintenance"), true, true, true))
        assertFalse(approved.copy(remoteUpdates = true, remoteDisplay = true, display = DisplayMode()).controlsEnabled)
    }

    @Test fun phoneRejectsOldAndPendingAdminGrantsAndKeepsPersonalAlertsAndFinder() {
        val store = SettingsStore(app)
        val saved = approved.copy(reports = true, shareLocation = true, commands = true, remoteAudio = true,
            remoteDisplay = true, remoteUpdates = true, remoteReboot = true, capture = true)
        store.save(saved)
        val prefs = app.getSharedPreferences("view", 0)
        prefs.edit().putBoolean("kiosk", false).apply() // stale grants from a previous client
        val phone = checkNotNull(store.read())
        assertFalse(phone.controlsEnabled || phone.commands || phone.remoteDisplay || phone.remoteAudio ||
            phone.remoteUpdates || phone.remoteReboot || phone.capture || saved.sameDelivery(phone))
        assertTrue(phone.localAccess && phone.reports && phone.shareLocation)
        val report = Status.read(app, phone, "Dashboard")
        assertTrue(report.levels.isEmpty() && report.display == null && !report.capture)
        assertTrue(Command.entries.none { Request(it, "pending").allowed(phone) })
        val volume = event("command_volume_level").put("hass_confirm_id", "a".repeat(32))
            .put("data", JSONObject().put("command", 4).put("media_stream", "music_stream"))
        assertNull(phone.destination(volume, true, true, true))
        assertNull(Gate(app.getSharedPreferences("old-gate", 0)).accept(volume, 2000, phone))
        assertNull(phone.destination(event("view_maintenance"), true, true, true))
        assertNull(phone.destination(event(CaptureRequest.MESSAGE), true, true, true))
        val alarm = event("command_volume_level").put("data", JSONObject()
            .put("priority", "high").put("ttl", 0).put("media_stream", "alarm_stream").put("command", 100))
        assertNull(phone.destination(alarm, false, false, true))
        assertNull(phone.destination(alarm, true, true, false))
        for (msg in listOf("view_find_phone", "view_stop_ring", "hello"))
            assertEquals(Destination.ALERT, phone.destination(event(msg), false, true, true))
        val again = phone.copy(display = saved.display)
        assertFalse(again.controlsEnabled)
        store.save(again)
        for (key in listOf("dashboardCapture", "remoteDisplay", "remoteAudio", "commands", "remoteUpdates", "remoteReboot"))
            assertFalse(prefs.getBoolean(key, true))
        assertEquals(Product.kiosk, again.copy(remoteAudio = true).controlsEnabled)
    }

    @Test fun backgroundSessionsRecheckSsidPermissionAndSavedConsentBeforeEveryOperation() {
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_LOCAL_NETWORK, Manifest.permission.ACCESS_FINE_LOCATION)
        shadowOf(app).denyPermissions(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
        var wifi: String? = home
        val routes = HomeRoutes(app, backgroundLocation = true) { wifi }
        assertNull(routes.resolve(approved, push = true))
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
        assertEquals(local, routes.resolve(approved, push = true))
        var current = approved
        val session = Session.forDelivery(routes, approved, local) { check(current.sameDelivery(approved)) }
        session.checkRoute()
        for (changed in listOf(null, "wifi:Elsewhere")) {
            wifi = changed
            assertFailsWith<ConnectionFailure> { session.checkRoute() }
        }
        wifi = home
        current = approved.copy(installId = "other")
        assertFailsWith<IllegalStateException> { session.checkRoute() }
        current = approved.copy(localAccess = false)
        assertFailsWith<IllegalStateException> { session.checkRoute() }
        current = approved
        shadowOf(app).denyPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        assertFailsWith<ConnectionFailure> { session.checkRoute() }
        assertFalse(LocationSharing.enabled(approved))
    }
}
