package com.smartqasa.view

import android.Manifest
import android.os.Looper
import android.os.PowerManager
import com.smartqasa.view.browser.Problem
import com.smartqasa.view.connection.ChannelIO
import com.smartqasa.view.connection.ConnectionFailure
import com.smartqasa.view.connection.DeviceIdentity
import com.smartqasa.view.connection.ViewError
import com.smartqasa.view.connection.ViewFailure
import com.smartqasa.view.connection.ViewProtocol
import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.core.DisplayMode
import com.smartqasa.view.core.HomeNetwork
import com.smartqasa.view.mobile.AlertOptions
import com.smartqasa.view.mobile.ConnectionMode
import com.smartqasa.view.mobile.ConnectionPolicy
import com.smartqasa.view.mobile.DiagnosticHistory
import com.smartqasa.view.mobile.Outcome
import com.smartqasa.view.mobile.PushChannel
import com.smartqasa.view.mobile.SensorPlan
import com.smartqasa.view.mobile.wantsDelivery
import java.io.IOException
import java.net.SocketTimeoutException
import java.security.KeyPairGenerator
import java.security.spec.ECGenParameterSpec
import javax.net.ssl.SSLException
import kotlin.test.*
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37])
class ConnectionPolicyTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val wifi = HomeNetwork.wifi("Private")
    private val local = checkNotNull(Dashboard.forSetup("http://192.168.0.4:8123/portal"))
    private val external = checkNotNull(Dashboard.forSetup("https://outside.example.org/portal"))
    private val home = Configuration(external, DisplayMode(Product.kiosk), "sealed", wifi,
        installId = "demo", reports = true)
    private val options get() = AlertOptions(app)

    @Test fun companionModesChangeOnlyTheBackgroundConnectionWithLocalApproval() {
        SettingsStore(app).save(home)
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        options.set(home, "messages", true)
        fun send(value: String) = ConnectionPolicy.companion(app, home,
            JSONObject().put("persistent", value)).also { shadowOf(Looper.getMainLooper()).idle() }
        assertEquals(Outcome.DENIED, send("always"))
        ConnectionPolicy.allowCommands(app, home, true)
        assertEquals(Outcome.UNSUPPORTED, send("automatic"))
        assertEquals(ConnectionMode.AUTOMATIC, ConnectionPolicy.read(app, home))
        assertEquals(Outcome.APPLIED, send("home_wifi"))
        assertFalse(ConnectionPolicy.allowed(app, home) { null })
        assertTrue(ConnectionPolicy.allowed(app, home) { wifi })
        assertEquals(Outcome.APPLIED, send("screen_on"))
        val power = shadowOf(app.getSystemService(PowerManager::class.java))
        power.setIsInteractive(false)
        assertFalse(ConnectionPolicy.allowed(app, home) { error("No SSID needed") })
        power.setIsInteractive(true)
        assertTrue(ConnectionPolicy.allowed(app, home) { error("No SSID needed") })
        assertEquals(Outcome.APPLIED, send("never"))
        assertFalse(ConnectionPolicy.allowed(app, home) { wifi })
        assertFalse(options.any(home))
        assertTrue(options.enabled(home, "messages"))
        assertTrue(home.wantsDelivery(true, false, true, false))
        assertEquals(Outcome.APPLIED, send("always"))
        assertTrue(options.any(home))
        assertEquals(ConnectionMode.ALWAYS, ConnectionPolicy.read(app, home))
        assertFalse(SensorPlan.read(app, home).background)
        assertFalse(options.enabled(home, "find"))
    }

    @Test fun commandsCannotOutlivePermissionOrRegistrationOrChooseAnUnsavedWifi() {
        val saved = home.copy(network = null)
        SettingsStore(app).save(saved)
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        ConnectionPolicy.allowCommands(app, saved, true)
        fun send(value: String) = ConnectionPolicy.companion(app, saved, JSONObject().put("persistent", value))
        assertEquals(Outcome.DENIED, send("always"))
        options.set(saved, "messages", true)
        assertEquals(Outcome.DENIED, send("home_wifi"))
        assertEquals(Outcome.APPLIED, send("always"))
        ConnectionPolicy.allowCommands(app, saved, false)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(ConnectionMode.AUTOMATIC, ConnectionPolicy.read(app, saved))
        ConnectionPolicy.allowCommands(app, saved, true)
        shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        assertEquals(Outcome.DENIED, send("always"))
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val other = saved.copy(installId = "replacement")
        SettingsStore(app).save(other)
        assertEquals(Outcome.DENIED, send("always"))
        assertFalse(ConnectionPolicy.remote(app, other))
        ConnectionPolicy.retain(app, other)
        ConnectionPolicy.allowCommands(app, saved, true)
        assertFalse(ConnectionPolicy.remote(app, saved))
    }

    @Test fun policiesOnlyControlTheBackgroundSubscription() {
        assertEquals(ConnectionMode.AUTOMATIC, ConnectionPolicy.read(app, home))
        assertFalse(options.any(home))
        assertTrue(ConnectionPolicy.set(app, home, ConnectionMode.ALWAYS))
        assertTrue(options.any(home))
        assertTrue(ConnectionPolicy.allowed(app, home) { error("No SSID needed") })
        assertFalse(options.enabled(home, "messages") || options.enabled(home, "find"))
        assertFalse(SensorPlan.read(app, home).background)
        assertTrue(ConnectionPolicy.set(app, home, ConnectionMode.HOME_WIFI))
        for (network in listOf(null, "wifi:Elsewhere", HomeNetwork.VPN, HomeNetwork.ETHERNET))
            assertFalse(ConnectionPolicy.allowed(app, home) { network })
        assertTrue(ConnectionPolicy.allowed(app, home) { wifi })
        assertTrue(home.wantsDelivery(true, false, false, false))
        assertFalse(ConnectionPolicy.allowed(app, home.copy(network = null)) { null })
        assertFalse(ConnectionPolicy.set(app, home.copy(network = HomeNetwork.VPN), ConnectionMode.HOME_WIFI))
        assertFalse(ConnectionPolicy.set(app, home.copy(credential = null), ConnectionMode.ALWAYS))
        assertFalse(ConnectionPolicy.set(app, home.copy(dashboard = local), ConnectionMode.ALWAYS))
        assertTrue(ConnectionPolicy.set(app, home, ConnectionMode.AUTOMATIC))
        assertFalse(options.any(home))
    }

    @Test @Config(sdk = [27, 37])
    fun diagnosticsRequireSharingAndNeverIncludeAddressOrMessageContent() {
        SettingsStore(app).save(home)
        ConnectionPolicy.retain(app, home)
        val fields = JSONObject()
        ConnectionPolicy.attach(app, home, external, fields)
        val data = fields.getJSONObject(ConnectionPolicy.KEY)
        assertEquals(setOf("method","attempts","successes","background_restricted","last_error","notifications"),
            data.keys().asSequence().toSet())
        assertEquals("external", data.getString("method"))
        assertFalse(data.getBoolean("notifications"))
        assertFalse(listOf("outside", "demo", "sealed", "Private").any(fields.toString()::contains))
        assertEquals(0, data.getInt("attempts"))
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            options.set(home, "messages", true)
            shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
            ConnectionPolicy.attach(app, home, external, fields)
            assertFalse(fields.getJSONObject(ConnectionPolicy.KEY).getBoolean("notifications"))
            shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
            ConnectionPolicy.attach(app, home, external, fields)
            assertTrue(fields.getJSONObject(ConnectionPolicy.KEY).getBoolean("notifications"))
        }
        ConnectionPolicy.attach(app, home.copy(reports = false), external, fields)
        assertTrue(fields.has(ConnectionPolicy.KEY) && fields.isNull(ConnectionPolicy.KEY))
        val link = checkNotNull(Dashboard.forSetup("https://demo.ui.nabu.casa"))
        val linked = Configuration(local, home.display, "sealed", wifi, link.origin, "demo")
        assertEquals("internal", ConnectionPolicy.method(linked, local))
        assertEquals("link", ConnectionPolicy.method(linked, link))
    }

    @Test fun onlyCompletedHandshakesEnterTheLastTwentyAndOldRegistrationsCannotWrite() {
        SettingsStore(app).save(home)
        assertTrue(ConnectionPolicy.set(app, home, ConnectionMode.ALWAYS))
        repeat(7) { ConnectionPolicy.record(app, home, "server", true) }
        repeat(18) { ConnectionPolicy.record(app, home, "connected", true) }
        ConnectionPolicy.record(app, home, "disconnected")
        ConnectionPolicy.record(app, home, "timeout")
        ConnectionPolicy.record(app, home, "secret address", true)
        val stats = ConnectionPolicy.status(app, home)
        assertEquals(20, stats.attempts)
        assertEquals(18, stats.successes)
        assertEquals("timeout", stats.lastError)
        assertFalse(stats.connected)
        val next = home.copy(installId = "another")
        ConnectionPolicy.retain(app, next)
        ConnectionPolicy.record(app, home, "invalid", true)
        for (candidate in listOf(home, next)) {
            assertEquals(ConnectionMode.AUTOMATIC, ConnectionPolicy.read(app, candidate))
            assertEquals(0, ConnectionPolicy.status(app, candidate).attempts)
        }
        ConnectionPolicy.record(app, next, "offline")
        ConnectionPolicy.clearStatistics(app, next)
        assertEquals("none", ConnectionPolicy.status(app, next).lastError)
    }

    @Test fun errorsAndSensorHistoryUseResultCodesOnly() = runBlocking {
        SettingsStore(app).save(home)
        assertEquals("timeout", ConnectionPolicy.error(SocketTimeoutException("private")))
        assertEquals("certificate", ConnectionPolicy.error(SSLException("private")))
        assertEquals("authentication", ConnectionPolicy.error(ConnectionFailure(Problem.SESSION)))
        assertEquals("authorization", ConnectionPolicy.error(ViewFailure(ViewError.AUTHORIZATION)))
        assertEquals("invalid_report", ConnectionPolicy.error(ViewFailure(ViewError.INVALID_REPORT)))
        assertTrue(ConnectionPolicy.sample(app, home) { true })
        assertFalse(ConnectionPolicy.sample(app, home) { false })
        assertFailsWith<IOException> { ConnectionPolicy.sample(app, home) { throw IOException("private") } }
        assertEquals(listOf("failed", "rejected", "sent"), DiagnosticHistory.entries(app, home).map { it.result })
    }

    @Test fun diagnosticsAreNegotiatedOnlyOnSubscriptionsAndNfcOnlyOnIndependentSessions() = runBlocking {
        val key = DeviceIdentity(KeyPairGenerator.getInstance("EC").apply {
            initialize(ECGenParameterSpec("secp256r1"))
        }.generateKeyPair())
        suspend fun open(subscribe: Boolean, advertise: Boolean): ViewProtocol {
            val features = JSONArray().put("device_permissions")
            if (advertise) features.put(ConnectionPolicy.KEY).put("nfc_tags_v1")
            val wire = object : ChannelIO {
                var id = 0
                override fun send(message: JSONObject) { id = message.getInt("id") }
                override suspend fun read(): JSONObject {
                    val response = JSONObject().put("features", features)
                    if (id == 1) response.put("nonce","a".repeat(64)) else response.put("install_id",key.id)
                    return JSONObject().put("id", id).put("type","result").put("result",response).put("success",true)
                }
                override fun binary(data: ByteArray) = error("unexpected")
                override fun close() = Unit
            }
            return ViewProtocol(wire).apply { open(key, subscribe) }
        }
        for (advertise in listOf(true, false)) {
            val sub = open(true, advertise)
            assertEquals(advertise, PushChannel(sub).supportsConnectionDiagnostics)
            assertFalse(sub.supportsNfcTags)
            val once = open(false, advertise)
            assertEquals(advertise, once.supportsNfcTags)
            assertFalse(once.offered(ConnectionPolicy.KEY))
        }
    }
}
