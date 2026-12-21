package com.smartqasa.view

import android.Manifest
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.net.ConnectivityManager
import android.view.View
import android.widget.CheckBox
import androidx.lifecycle.ViewModelProvider
import com.smartqasa.view.connection.SetupState
import com.smartqasa.view.connection.Step
import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.core.DisplayMode
import com.smartqasa.view.core.HomeNetwork
import com.smartqasa.view.mobile.*
import com.smartqasa.view.updates.Distribution
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import kotlin.test.*

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37])
class ManagedDefaultsTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val store get() = SettingsStore(app)
    private val options get() = AlertOptions(app)
    private val site = checkNotNull(Dashboard.forSetup("https://home.example.org/"))
    private val fresh = Configuration(site, DisplayMode(kiosk = true), "sealed", installId = "abc", reports = true)
    private val grantIds = listOf(R.id.remoteUpdates, R.id.maintenance, R.id.remoteReboot, R.id.findPhone, R.id.dashboardCapture)
    private val owner get() = ComponentName(app, "com.smartqasa.view.mobile.ViewAdmin")
    private fun provision() {
        shadowOf(app.getSystemService(DevicePolicyManager::class.java)).apply {
            setActiveAdmin(owner)
            setDeviceOwner(owner)
        }
    }

    private fun review(home: Configuration = fresh): MainActivity {
        provision()
        shadowOf(app.getSystemService(ConnectivityManager::class.java)).setActiveNetworkInfo(null)
        val tablet = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        ViewModelProvider(tablet)[SetupState::class.java].apply {
            result = home
            go(Step.DONE)
        }
        assertNull(store.read())
        return tablet
    }

    @Test fun firstReviewPreselectsOnlyTheseFiveAndNeverGrantsRuntimePermissions() {
        val tablet = review()
        for (id in grantIds) assertTrue(tablet.findViewById<CheckBox>(id).isChecked)
        assertFalse(options.any(fresh))
        tablet.findViewById<View>(R.id.next).performClick()
        val saved = checkNotNull(store.read())
        assertTrue(saved.commands && saved.remoteUpdates && saved.remoteReboot && saved.capture)
        assertTrue(options.enabled(saved, "find"))
        assertFalse(options.enabled(saved, "messages"))
        assertFalse(saved.overnight || saved.beta || saved.shareLocation || saved.localAccess ||
            saved.remoteAudio || saved.remoteDisplay || saved.remoteProtection)
        assertFalse(store.firstManagedSetup(saved))
        shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val effective = DevicePermissions.read(app, saved, foreground = true, service = true)
        assertTrue(effective.reboot)
        assertFalse(effective.finder)
        assertFalse(DevicePermissions.read(app, saved, foreground = false, service = true).reboot)
        assertFalse(DevicePermissions.read(app, saved.copy(reports = false), true, true).reboot)
        val status = Status.read(app, saved, "Dashboard").fields()
        assertTrue(status.getBoolean("view_remote_maintenance"))
        assertTrue(status.getBoolean("view_remote_updates"))
        assertTrue(status.getBoolean("dashboard_capture"))
        assertFalse(status.getBoolean("view_overnight"))
        assertFalse(status.has("finder") || status.has("reboot"))
    }

    @Test fun captureCannotTurnOnStatusAndChoicesCanBeDeclined() {
        val tablet = review(fresh.copy(reports = false))
        val capture = tablet.findViewById<CheckBox>(R.id.dashboardCapture)
        assertFalse(capture.isEnabled || capture.isChecked)
        tablet.findViewById<View>(R.id.skipManaged).performClick()
        val saved = checkNotNull(store.read())
        assertFalse(saved.controlsEnabled || saved.reports || options.any(saved))
        assertFalse(saved.copy(reports = true).capture)
        assertFalse(store.firstManagedSetup(fresh))
    }

    @Test fun statusOffDoesNotAuthorizeAdministrationOrSilentlySelectCaptureLater() {
        val tablet = review(fresh.copy(reports = false))
        tablet.findViewById<View>(R.id.next).performClick()
        val saved = checkNotNull(store.read())
        assertFalse(saved.reports || saved.capture || saved.shareLocation)
        assertTrue(options.enabled(saved, "find"))
        assertFalse(DevicePermissions.canReboot(app, saved))
        assertFalse(saved.copy(reports = true).capture)
    }

    @Test fun unownedLegacyMaintenanceNeverCreatesRebootAuthority() {
        val prefs = app.getSharedPreferences("view", 0)
        prefs.edit().putString("address", site.url).putBoolean("kiosk", true)
            .putString("installId", "legacy").putString("credential", "session")
            .putBoolean("commands", true).commit()
        val saved = store.read()!!
        assertTrue(saved.commands)
        assertFalse(saved.remoteReboot)
        store.save(saved)
        provision()
        assertFalse(store.read()!!.remoteReboot)
    }

    @Test fun freshOwnerMayKeepOnlyRebootAndIndependentlyRevokeIt() {
        val tablet = review()
        for (id in grantIds - R.id.remoteReboot) tablet.findViewById<CheckBox>(id).performClick()
        tablet.findViewById<View>(R.id.next).performClick()
        val home = checkNotNull(store.read())
        assertFalse(home.commands || home.remoteUpdates || home.capture || options.any(home))
        assertTrue(Request(Command.REBOOT, "test").allowed(home))
        assertFalse(Request(Command.RESTART, "test").allowed(home))
        assertFalse(Request(Command.CLEAR_CACHE, "test").allowed(home))
        assertTrue(DevicePermissions.read(app, home, true, false).reboot)
        assertFalse(Distribution.report(app, home)!!.remote)
        for (cmd in listOf(Command.CHECK_UPDATE, Command.UPDATE_VIEW, Command.CHANNEL_BETA,
            Command.CHANNEL_STABLE, Command.OVERNIGHT_ON, Command.OVERNIGHT_OFF)) {
            assertEquals(Outcome.DENIED, Distribution.command(app, home, cmd) { fail("unauthorized setting") })
        }
        val other = home.copy(remoteReboot = false, commands = true)
        assertFalse(Request(Command.REBOOT, "test").allowed(other))
        assertTrue(Request(Command.RESTART, "test").allowed(other))
        assertTrue(Request(Command.CLEAR_CACHE, "test").allowed(other))
        store.save(other)
        assertFalse(store.read()!!.remoteReboot)
        assertFalse(DevicePermissions.read(app, store.read()!!, true, false).reboot)
    }

    @Test fun legacyBundledChoiceMigratesOnceAndCannotResurrect() {
        provision()
        val prefs = app.getSharedPreferences("view", 0)
        for (legacy in listOf(false, true)) {
            prefs.edit().clear().putString("address", site.url).putBoolean("kiosk", true)
                .putString("installId", "legacy").putString("credential", "session")
                .putBoolean("remoteUpdates", false).putBoolean("commands", legacy)
                .putBoolean("beta", true).commit()
            val before = checkNotNull(store.read())
            assertFalse(store.firstManagedSetup(before))
            assertEquals(legacy, before.remoteReboot)
            assertFalse(before.remoteUpdates || before.overnight || before.capture || options.any(before))
            assertTrue(before.beta)
            store.save(before.copy(commands = true, remoteReboot = false))
            val updated = checkNotNull(store.read())
            assertFalse(updated.remoteReboot || updated.remoteUpdates)
            assertTrue(updated.commands)
            assertFalse(updated.copy(credential = "renewed").remoteReboot)
        }
        store.revoke("legacy")
        val removed = store.read()!!
        assertFalse(removed.registered || removed.controlsEnabled || removed.remoteReboot)
        assertFalse(removed.copy(installId = "next").controlsEnabled)
        assertFalse(store.firstManagedSetup(fresh))
    }

    @Test fun unprovisionedPhoneAndReplacementRegistrationNeverInheritOwnerGrants() {
        assertFalse(store.firstManagedSetup(fresh))
        val approved = fresh.withManagedChoices(ManagedGrant.entries.toSet())
        assertFalse(DevicePermissions.read(app, approved, true, true).reboot)
        assertNull(Distribution.report(app, approved))
        provision()
        assertFalse(store.firstManagedSetup(fresh.copy(display = DisplayMode())))
        assertFalse(store.firstManagedSetup(fresh.copy(installId = null)))
        assertFalse(store.firstManagedSetup(fresh.copy(credential = "")))
        assertFalse(approved.copy(display = DisplayMode()).copy(display = fresh.display).controlsEnabled)
        assertFalse(approved.copy(installId = "new").controlsEnabled)
        assertFalse(approved.copy(dashboard = checkNotNull(Dashboard.forSetup("https://other.example.org/"))).controlsEnabled)
        assertFalse(approved.sameDelivery(approved.copy(capture = false)))
        assertFalse(approved.copy(reports = false).copy(reports = true).capture)
        store.save(approved)
        store.revoke("abc")
        assertFalse(store.read()!!.capture)
        assertFalse(store.firstManagedSetup(fresh.copy(installId = "new")))
    }

    @Test fun localHttpWaitsForSeparateConsentAndDoesNotFollowAChangedRoute() {
        val local = fresh.copy(dashboard = checkNotNull(Dashboard.forSetup("http://192.168.1.25/")),
            network = HomeNetwork.wifi("Lab"))
        val tablet = review(local)
        tablet.findViewById<View>(R.id.next).performClick()
        val saved = store.read()!!
        assertFalse(saved.localAccess || saved.controlsEnabled || options.any(saved) || saved.capture)
        assertEquals(ManagedGrant.entries.toSet(), saved.pending)
        assertTrue(saved.copy(network = HomeNetwork.wifi("Guest")).pending.isEmpty())
        assertTrue(saved.copy(installId = "another").pending.isEmpty())
        assertTrue(saved.copy(credential = "renewed").pending.isEmpty())
        assertFalse(ManagedGrant.CAPTURE in saved.copy(reports = false).pending)
        val active = saved.copy(localAccess = true).withManagedChoices(saved.pending - ManagedGrant.REBOOT)
        assertTrue(active.remoteUpdates && active.commands && active.capture && active.localAccess)
        assertFalse(active.remoteReboot || active.overnight || active.beta)
        assertTrue(active.pending.isEmpty())
        assertNull(active.deliveryRoute("wifi:Guest"))
        val revoked = active.copy(localAccess = false)
        assertFalse(revoked.copy(localAccess = true).controlsEnabled)
        assertFalse(revoked.capture)
    }

    @Test fun localAppGrantIsIndependentAndSurvivesOnlyWithinItsOwnerRegistration() {
        provision()
        val local = checkNotNull(Dashboard.forSetup("http://192.168.1.25/"))
        val selected = fresh.copy(network = HomeNetwork.wifi("Lab"), internalOrigin = local.origin)
        val approved = selected.copy(localAccess = true).copy(manageApps = true)
        store.save(approved)
        val restored = assertNotNull(store.read())
        assertTrue(restored.localApps && restored.manageApps)
        assertEquals(local.origin, restored.appRoute("wifi:Lab")?.origin)
        assertEquals(site.origin, restored.appRoute("wifi:Other")?.origin)
        app.getSharedPreferences("view", 0).edit().remove("localApps").commit()
        val old = assertNotNull(store.read())
        assertTrue(old.manageApps && old.localAccess && !old.localApps)
        assertEquals(site.origin, old.appRoute("wifi:Lab")?.origin)
        store.save(approved)
        store.revoke("abc")
        assertFalse(assertNotNull(store.read()).localApps)
    }
}
