package com.smartqasa.view

import android.content.Intent
import com.smartqasa.view.connection.Vault
import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.core.DisplayMode
import com.smartqasa.view.core.HomeNetwork
import com.smartqasa.view.mobile.AlertOptions
import com.smartqasa.view.mobile.NotificationLedger
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31], shadows = [NotificationNavigationTest.TestVault::class])
class NotificationNavigationTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val site = checkNotNull(Dashboard.forSetup("https://home.example.org/smartqasa-portal"))
    private val home = Configuration(site, DisplayMode(kiosk = Product.kiosk), "fixture",
        HomeNetwork.ETHERNET, installId = "registration", internalOrigin = "http://192.168.1.2:8123",
        localAccess = true)
    private val receipt = "3".repeat(32)

    // Robolectric has no device Keystore. Require the same purpose and approved addresses to open.
    @Implements(Vault::class, isInAndroidSdk = false)
    class TestVault {
        private val sealedValues = mutableMapOf<List<String?>, String>()

        @Implementation fun seal(token: String, origin: String, remote: String?, internalOrigin: String?): String {
            val blob = UUID.randomUUID().toString()
            sealedValues[listOf(blob, origin, remote, internalOrigin)] = token
            return blob
        }

        @Implementation fun open(blob: String, origin: String, remote: String?, internalOrigin: String?) =
            sealedValues.getValue(listOf(blob, origin, remote, internalOrigin))
    }

    @Test fun dashboardPathsPreserveFrontendQueryAndFragment() {
        for (path in listOf("/", "/portal", "/lovelace/garage", "/dashboard-home/front", "/smartqasa-portal?k=1#entry",
            "/custom-floor/kitchen", "/map", "/energy", "/todo", "/history", "/logbook", "/calendar")) {
            assertEquals(site.origin + path, NotificationNavigation.route(site, path)?.url)
        }
        assertEquals(site.origin + "/lovelace/front?detail=1&external_auth=1#camera",
            NotificationNavigation.route(site, "/lovelace/front?detail=1#camera")?.forFrontend())
        for (path in listOf("", "https://other.example.org/", "//other.example.org", "intent://x", "app://x",
            "/auth", "/api/websocket", "/local/untrusted.html", "/config", "/developer-tools/yaml",
            "/lovelace/../api/", "/lovelace/%2e./api", "/lovelace/%2f", "/lovelace/%255c",
            "/lovelace?to=%00", "/lovelace/?access_token=123", "/lovelace#%74oken=private",
            "/lovelace\\a", "/lovelace/" + "x".repeat(2040))) {
            assertNull(NotificationNavigation.route(site, path), path)
        }
    }

    @Test fun immutableDistinctTapsAreBoundToTheLiveHomeAndNotification() {
        AlertOptions(app).set(home, "messages", true)
        NotificationLedger.record(app, home, receipt, "door", 0)
        val body = assertNotNull(NotificationNavigation.pending(app, home, "/lovelace/front", "$receipt:body"))
        val button = assertNotNull(NotificationNavigation.pending(app, home, "/map", "$receipt:0"))
        assertNotEquals(body, button)
        assertTrue(body.isImmutable)
        val intent = shadowOf(body).savedIntent
        assertEquals(MainActivity::class.java.name, intent.component?.className)
        assertFalse(intent.dataString.orEmpty().contains(receipt))
        assertFalse(intent.dataString.orEmpty().contains("lovelace"))
        val tap = assertNotNull(NotificationNavigation.tap(app, home, intent))
        val local = assertNotNull(home.route(HomeNetwork.ETHERNET))
        assertEquals("http://192.168.1.2:8123/lovelace/front",
            tap.destination(app, home, local, HomeNetwork.ETHERNET)?.url)
        assertEquals(site.origin + "/lovelace/front", tap.destination(app, home, site, null)?.url)
        assertNull(tap.destination(app, home, local, null))
        assertNull(NotificationNavigation.tap(app, home.copy(installId = "other"), intent))
        assertNull(NotificationNavigation.tap(app, home, Intent(intent).replaceExtras(shadowOf(button).savedIntent)))
        assertNull(NotificationNavigation.tap(app, home, Intent(intent).putExtra("notification_page", receipt)))
        assertNull(NotificationNavigation.tap(app, home, Intent(intent).addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)))
        AlertOptions(app).set(home, "messages", false)
        assertNull(tap.destination(app, home, site, null))
        AlertOptions(app).set(home, "messages", true)
        NotificationLedger.record(app, home, "4".repeat(32), "door", 0)
        assertNull(NotificationNavigation.tap(app, home, intent))
        assertNull(tap.destination(app, home, site, null))
    }
}
