package com.smartqasa.view

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.core.DisplayMode
import com.smartqasa.view.core.HomeNetwork
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import kotlin.test.*

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31, 37])
class SessionSettingsTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val store get() = SettingsStore(app)
    private val local = checkNotNull(Dashboard.forSetup("http://192.168.3.4:8123/portal?area=1#light"))
    private val sensors = setOf("phone_power_save", "phone_wifi_enabled")
    private val mode = DisplayMode(kiosk = Product.kiosk, keepAwake = false, brightness = 57)
    private val initial = Configuration(local, mode, "old", HomeNetwork.wifi("Home"), installId = "device",
        reports = true, commands = true, remoteDisplay = true, remoteAudio = true, remoteUpdates = true,
        beta = true, overnight = true, shareLocation = true, localAccess = true, capture = true,
        remoteProtection = true, remoteReboot = true, manageApps = true, localApps = true, phoneSensors = sensors)
    private fun read() = checkNotNull(store.read())
    private fun settings() = app.getSharedPreferences("view", Context.MODE_PRIVATE).all - "credential"

    @BeforeTest fun provision() {
        if (Product.managed) {
            val admin = ComponentName(app, "com.smartqasa.view.mobile.ViewAdmin")
            shadowOf(app.getSystemService(DevicePolicyManager::class.java)).apply {
                setActiveAdmin(admin)
                setDeviceOwner(admin)
            }
        }
    }

    @Test fun expiredLoginKeepsEveryChoiceOnTrustedHttp() {
        store.save(initial)
        val saved = read()
        val before = settings()
        assertTrue(saved.localAccess)
        assertEquals(Product.managed, saved.remoteUpdates && saved.localApps && saved.remoteProtection)
        assertEquals(Product.kiosk, saved.capture)
        if (!Product.kiosk) assertEquals(sensors, saved.phoneSensors)
        assertFalse(saved.copy(credential = "other").localAccess)
        store.save(assertNotNull(store.afterSignIn(saved, "new")))
        assertEquals("new", read().credential)
        assertEquals(before, settings())
    }

    @Test fun signedOutRestartAndDisplayEditsKeepTheInactiveChoices() {
        store.save(initial)
        val before = settings()
        store.signedOut(read())
        val inactive = read()
        assertFalse(inactive.registered || inactive.controlsEnabled || inactive.deliveryEnabled)
        assertFalse(inactive.localAccess || inactive.remoteUpdates || inactive.manageApps)
        assertTrue(inactive.phoneSensors.isEmpty())
        store.save(inactive.copy(display = mode.copy(brightness = 44)))
        store.save(assertNotNull(store.afterSignIn(inactive, "new")))
        assertEquals(before + ("brightness" to 44), settings())
    }

    @Test fun changesWhileSignedOutStillInvalidateAffectedGrants() {
        store.save(initial)
        val ended = store.signedOut(read())
        store.save(ended.copy(dashboard = checkNotNull(local.withPath("/different"))))
        val path = assertNotNull(store.afterSignIn(read(), "new"))
        assertFalse(path.capture)
        assertEquals(Product.managed, path.manageApps)
        store.pinChangedWhileSignedOut()
        val pin = assertNotNull(store.afterSignIn(read(), "new"))
        assertFalse(pin.remoteProtection || pin.manageApps || pin.localApps)
        assertEquals(Product.managed, pin.remoteUpdates)
        store.save(read().copy(network = HomeNetwork.wifi("Different")))
        assertNull(store.afterSignIn(ended, "new"))
        val changed = assertNotNull(store.afterSignIn(read(), "new"))
        assertFalse(changed.localAccess || changed.controlsEnabled)
        if (!Product.kiosk) assertEquals(sensors, changed.phoneSensors)
    }

    @Test fun waitingChoicesDoNotAuthorizeLocalAccessOrGetDiscarded() {
        store.save(initial.copy(localAccess = false).withManagedChoices(ManagedGrant.entries.toSet()))
        val before = settings()
        val ended = store.signedOut(read())
        store.save(assertNotNull(store.afterSignIn(ended, "new")))
        assertFalse(read().localAccess)
        assertTrue(ManagedGrant.FINDER in read().pending)
        assertEquals(before, settings())
    }

    @Test fun lastChoiceWinsEvenWhenItTurnsOffAnOptionDuringCloudLogin() {
        store.save(initial.copy(remote = "https://example.ui.nabu.casa", alwaysRemote = true,
            previousExternal = "https://remote.example.org"))
        val old = read()
        assertTrue(old.cloud && old.alwaysRemote)
        store.save(old.copy(remoteUpdates = false, remoteAudio = false, shareLocation = false,
            phoneSensors = emptySet(), overnight = false, capture = false))
        val before = settings()
        store.save(assertNotNull(store.afterSignIn(old, "new")))
        assertEquals(before, settings())
        assertFalse(read().remoteUpdates || read().shareLocation || read().overnight)
    }

    @Test fun changedSessionRouteOrRemovedRegistrationCannotRestore() {
        store.save(initial)
        val saved = read()
        for (other in listOf(saved.copy(credential = "moved"), saved.copy(installId = "other"),
            saved.copy(network = HomeNetwork.wifi("Other")), saved.copy(remote = "https://other.example.org"),
            saved.copy(internalOrigin = "http://192.168.3.12:8123"),
            saved.copy(dashboard = checkNotNull(Dashboard.forSetup("https://other.example.org"))))) {
            assertNull(store.afterSignIn(other, "new"))
        }
        store.revoke("device")
        assertNull(store.afterSignIn(saved, "new"))
    }
}
