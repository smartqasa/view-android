package com.smartqasa.view

import android.Manifest
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.view.View
import android.widget.CheckBox
import androidx.lifecycle.ViewModelProvider
import com.smartqasa.view.connection.SetupState
import com.smartqasa.view.connection.Step
import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.core.DisplayMode
import com.smartqasa.view.core.HomeNetwork
import com.smartqasa.view.kiosk.AndroidTabletPolicy
import com.smartqasa.view.kiosk.KioskLock
import com.smartqasa.view.kiosk.Verifier
import com.smartqasa.view.kiosk.startOnBoot
import com.smartqasa.view.mobile.*
import com.smartqasa.view.updates.Distribution
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetworkCapabilities
import org.robolectric.shadows.ShadowWifiInfo
import kotlin.test.*

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31, 37])
class ManagedDefaultsTest {
    private val app get() = RuntimeEnvironment.getApplication()
    @org.junit.Before fun grantLegacyReceiverPermission() {
        if (android.os.Build.VERSION.SDK_INT < 33)
            shadowOf(app).grantPermissions(app.packageName + ".DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
    }
    private val store get() = SettingsStore(app)
    private val options get() = AlertOptions(app)
    private val site = checkNotNull(Dashboard.forSetup("https://home.example.org/"))
    private val fresh = Configuration(site, DisplayMode(kiosk = true), "sealed", installId = "abc", reports = true)
    private val grantIds = listOf(R.id.remoteUpdates, R.id.maintenance, R.id.remoteReboot, R.id.findPhone,
        R.id.dashboardCapture, R.id.remoteDisplay, R.id.remoteAudio, R.id.remoteProtection, R.id.remoteApps,
        R.id.setupMessages)
    private val owner get() = ComponentName(app, "com.smartqasa.view.mobile.ViewAdmin")
    private fun provision() {
        shadowOf(app.getSystemService(DevicePolicyManager::class.java)).apply {
            setActiveAdmin(owner)
            setDeviceOwner(owner)
        }
    }

    private val localHome = fresh.copy(dashboard = checkNotNull(Dashboard.forSetup("http://192.168.1.25/")),
        network = HomeNetwork.wifi("Lab"))

    private fun wifi(ssid: String) {
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_LOCAL_NETWORK, Manifest.permission.ACCESS_FINE_LOCATION)
        val info = ShadowWifiInfo.newInstance()
        shadowOf(info).setSSID(ssid)
        shadowOf(app.getSystemService(WifiManager::class.java)).setConnectionInfo(info)
        val caps = ShadowNetworkCapabilities.newInstance()
        shadowOf(caps).addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
        val manager = app.getSystemService(ConnectivityManager::class.java)
        shadowOf(manager).setNetworkCapabilities(checkNotNull(manager.activeNetwork), caps)
    }

    private fun review(home: Configuration = fresh, ssid: String? = null): MainActivity {
        provision()
        if (ssid == null) shadowOf(app.getSystemService(ConnectivityManager::class.java)).setActiveNetworkInfo(null)
        else wifi(ssid)
        val tablet = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        ViewModelProvider(tablet)[SetupState::class.java].apply {
            result = home
            go(Step.DONE)
        }
        assertNull(store.read())
        return tablet
    }

    @Test fun firstReviewPreselectsRemoteSettingsAndStableOvernightWithoutGrantingAndroidPermissions() {
        shadowOf(app.getSystemService(android.app.NotificationManager::class.java)).setNotificationsEnabled(false)
        shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val tablet = review()
        for (id in grantIds + R.id.setupOvernight) {
            val choice = tablet.findViewById<CheckBox>(id)
            assertTrue(choice.isEnabled && choice.isChecked, tablet.resources.getResourceEntryName(id))
        }
        assertFalse(options.any(fresh))
        tablet.findViewById<View>(R.id.next).performClick()
        val saved = checkNotNull(store.read())
        assertTrue(saved.commands && saved.remoteUpdates && saved.remoteReboot && saved.capture)
        assertTrue(saved.remoteAudio && saved.remoteDisplay && saved.remoteProtection && saved.manageApps)
        assertTrue(options.enabled(saved, "find") && options.enabled(saved, "messages"))
        assertTrue(saved.overnight && saved.reports && saved.pending.isEmpty())
        assertFalse(saved.beta || saved.shareLocation || saved.localAccess || saved.localApps)
        assertFalse(store.firstManagedSetup(saved))
        assertFalse(options.permitted())
        val effective = DevicePermissions.read(app, saved, foreground = true, service = true)
        assertTrue(effective.reboot)
        assertFalse(effective.finder)
        assertFalse(DevicePermissions.read(app, saved, foreground = false, service = true).reboot)
        assertFalse(DevicePermissions.read(app, saved.copy(reports = false), true, true).reboot)
        val status = Status.read(app, saved, "Dashboard").fields()
        assertTrue(status.getBoolean("view_remote_maintenance"))
        assertTrue(status.getBoolean("view_remote_updates"))
        assertTrue(status.getBoolean("dashboard_capture"))
        assertTrue(status.getBoolean("view_overnight"))
        assertEquals("Stable", status.getString("view_channel"))
        assertEquals(saved.display.brightness, status.getInt("brightness"))
        assertFalse(status.has("finder") || status.has("reboot"))
    }

    @Test @Config(sdk = [29, 30])
    fun earlierDeviceOwnersCanUpdateViewWithoutOfferingThirdPartyAppManagement() {
        val tablet = review(localHome, "Lab")
        for (id in (grantIds - R.id.remoteApps) + listOf(R.id.setupOvernight, R.id.localAccess)) {
            val choice = tablet.findViewById<CheckBox>(id)
            assertTrue(choice.isEnabled && choice.isChecked, tablet.resources.getResourceEntryName(id))
        }
        assertNull(tablet.findViewById<View>(R.id.remoteApps))
        tablet.findViewById<View>(R.id.next).performClick()
        val saved = assertNotNull(store.read())
        assertTrue(saved.remoteUpdates && saved.overnight && saved.localAccess && saved.remoteReboot)
        assertFalse(saved.manageApps || saved.localApps || saved.beta)
        assertTrue(saved.pending.isEmpty())
        assertTrue(DevicePermissions.read(app, saved, true, false).reboot)
        assertFalse(DevicePermissions.read(app, saved, false, true).reboot)
        assertFalse(DevicePermissions.read(app, saved.copy(remoteReboot = false), true, false).reboot)
        val status = Status.read(app, saved, "Dashboard").fields()
        assertTrue(status.getBoolean("view_remote_updates") && status.getBoolean("view_overnight"))
        assertTrue(app.getSharedPreferences("tablet", 0).startOnBoot)
    }

    @Test @Config(sdk = [29, 30, 31, 37])
    fun dashboardOnlySetupOffersLocalUpdatesWithoutAnyHomeControls() {
        provision()
        shadowOf(app.getSystemService(ConnectivityManager::class.java)).setActiveNetworkInfo(null)
        val tablet = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val draft = ViewModelProvider(tablet)[SetupState::class.java]
        draft.mode = fresh.display
        draft.dashboardOnly = true
        draft.go(Step.DASHBOARD)
        val check = tablet.findViewById<CheckBox>(R.id.setupOvernight)
        assertTrue(check.isChecked)
        check.performClick()
        assertFalse(draft.automaticUpdates)
        draft.go(Step.DASHBOARD)
        assertFalse(tablet.findViewById<CheckBox>(R.id.setupOvernight).isChecked)
        tablet.findViewById<CheckBox>(R.id.setupOvernight).performClick()
        draft.result = Configuration(site, fresh.display, "sealed", reports = false)
        draft.go(Step.DONE)
        val saved = checkNotNull(store.read())
        assertTrue(saved.overnight)
        assertFalse(saved.registered || saved.reports || saved.beta || saved.controlsEnabled || saved.manageApps)
    }

    @Test fun aSavedProtectionChoiceDoesNotCreateAPinOrStartLockTask() {
        val tablet = review()
        tablet.findViewById<View>(R.id.next).performClick()
        assertTrue(checkNotNull(store.read()).remoteProtection)
        val verifier = Verifier(app.getSharedPreferences("control_pin", 0)) { _, _ -> "test" }
        val lock = KioskLock(app.getSharedPreferences("tablet", 0), AndroidTabletPolicy(tablet),
            app.packageName) { verifier.enabled }
        assertFalse(verifier.enabled || lock.remoteReady || lock.managed || lock.locked)
        assertTrue(verifier.set("1234", "0123456789012345"))
        assertTrue(lock.remoteReady)
        assertFalse(lock.managed || lock.locked)
    }

    @Test fun continuingWithoutRemoteAccessKeepsTheSelectedOvernightChoice() {
        val tablet = review()
        tablet.findViewById<View>(R.id.skipManaged).performClick()
        val saved = checkNotNull(store.read())
        assertFalse(saved.controlsEnabled || saved.manageApps || options.any(saved))
        assertTrue(saved.overnight && !saved.beta && saved.pending.isEmpty())
        assertFalse(store.firstManagedSetup(fresh))
    }

    @Test fun overnightCanBeDeclinedIndependentlyOfRemoteUpdates() {
        val tablet = review()
        tablet.findViewById<CheckBox>(R.id.setupOvernight).performClick()
        tablet.findViewById<View>(R.id.next).performClick()
        val saved = checkNotNull(store.read())
        assertTrue(saved.remoteUpdates)
        assertFalse(saved.overnight || saved.beta)
        store.save(saved.copy(commands = false))
        assertFalse(checkNotNull(store.read()).overnight)
    }

    @Test fun statusOffDisablesCaptureAndProtectionWithoutSilentlyEnablingThemLater() {
        val tablet = review(fresh.copy(reports = false))
        for (id in listOf(R.id.dashboardCapture, R.id.remoteProtection)) {
            val choice = tablet.findViewById<CheckBox>(id)
            assertFalse(choice.isEnabled || choice.isChecked)
        }
        tablet.findViewById<View>(R.id.next).performClick()
        val saved = checkNotNull(store.read())
        assertFalse(saved.reports || saved.capture || saved.remoteProtection || saved.shareLocation)
        assertTrue(saved.overnight && saved.remoteDisplay && saved.remoteAudio && saved.manageApps)
        assertTrue(options.enabled(saved, "find") && options.enabled(saved, "messages"))
        assertFalse(DevicePermissions.canReboot(app, saved))
        val resumed = saved.copy(reports = true)
        assertFalse(resumed.capture || resumed.remoteProtection)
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
        assertFalse(home.remoteDisplay || home.remoteAudio || home.remoteProtection || home.manageApps)
        assertTrue(home.overnight)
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
            assertFalse(before.remoteAudio || before.remoteDisplay || before.manageApps || before.remoteProtection)
            assertTrue(before.pending.isEmpty())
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

    @Test fun trustedHttpStartsWithRemoteControlsBootAndBothUpdateChoicesOn() {
        val tablet = review(localHome, "Lab")
        for (id in grantIds + listOf(R.id.localAccess, R.id.setupOvernight))
            assertTrue(tablet.findViewById<CheckBox>(id).isChecked, tablet.resources.getResourceEntryName(id))
        tablet.findViewById<View>(R.id.next).performClick()
        val saved = assertNotNull(store.read())
        assertTrue(saved.localAccess && saved.remoteUpdates && saved.overnight && saved.pending.isEmpty())
        assertTrue(saved.remoteDisplay && saved.remoteAudio && saved.remoteProtection)
        assertTrue(saved.capture && saved.commands && saved.remoteReboot && saved.localApps)
        assertTrue(options.enabled(saved, "find") && options.enabled(saved, "messages"))
        val prefs = app.getSharedPreferences("tablet", 0)
        assertTrue(prefs.startOnBoot)
        assertFalse(prefs.getBoolean("managed", false))
        assertFalse(saved.shareLocation)
        assertNull(saved.deliveryRoute(HomeNetwork.wifi("Guest")))
    }

    @Test fun localConsentAlsoWorksAlongsideCloudAndRespectsIndividualChoices() {
        val tablet = review(localHome.copy(remote = "https://home.ui.nabu.casa"), "Lab")
        tablet.findViewById<CheckBox>(R.id.remoteUpdates).performClick()
        tablet.findViewById<View>(R.id.next).performClick()
        val saved = assertNotNull(store.read())
        assertTrue(saved.localAccess && saved.localApps && saved.overnight && saved.commands)
        assertFalse(saved.remoteUpdates)
        assertEquals(localHome.dashboard.origin, saved.deliveryRoute(saved.network)?.origin)
        assertEquals(saved.remote, saved.deliveryRoute(null)?.origin)
    }

    @Test fun changingNetworksDuringReviewCannotApproveLocalHttp() {
        val tablet = review(localHome, "Lab")
        assertTrue(tablet.findViewById<CheckBox>(R.id.localAccess).isChecked)
        wifi("Guest")
        tablet.findViewById<View>(R.id.next).performClick()
        val saved = assertNotNull(store.read())
        assertFalse(saved.localAccess || saved.controlsEnabled)
        assertTrue(saved.overnight && ManagedGrant.UPDATES in saved.pending)
    }

    @Test fun noLocalAuthorizationOnAnUntrustedNetwork() {
        val tablet = review(localHome.copy(network = HomeNetwork.LESS_SECURE), "Lab")
        assertNull(tablet.findViewById<View>(R.id.localAccess))
        tablet.findViewById<View>(R.id.next).performClick()
        val saved = assertNotNull(store.read())
        assertFalse(saved.localAccess || saved.controlsEnabled)
    }

    @Test fun skippingRemoteAccessDisablesLocalHttpAndLeavesAutomaticUpdatesOn() {
        val tablet = review(localHome, "Lab")
        tablet.findViewById<View>(R.id.skipManaged).performClick()
        val saved = assertNotNull(store.read())
        assertFalse(saved.localAccess || saved.controlsEnabled || saved.manageApps || options.any(saved))
        assertTrue(saved.overnight && saved.pending.isEmpty())
    }

    @Test fun decliningLocalAccessSurvivesRedrawAndDoesNotFollowAChangedRoute() {
        val tablet = review(localHome, "Lab")
        tablet.findViewById<CheckBox>(R.id.localAccess).performClick()
        ViewModelProvider(tablet)[SetupState::class.java].go(Step.DONE)
        assertFalse(tablet.findViewById<CheckBox>(R.id.localAccess).isChecked)
        tablet.findViewById<View>(R.id.next).performClick()
        val saved = store.read()!!
        assertFalse(saved.localAccess || saved.controlsEnabled || saved.manageApps || saved.localApps)
        assertTrue(saved.overnight && saved.foregroundTextOnly && options.enabled(saved, "messages"))
        assertFalse(options.enabled(saved, "find"))
        assertEquals(ManagedGrant.entries.toSet(), saved.pending)
        assertTrue(saved.copy(network = HomeNetwork.wifi("Guest")).pending.isEmpty())
        assertTrue(saved.copy(installId = "another").pending.isEmpty())
        assertTrue(saved.copy(credential = "renewed").pending.isEmpty())
        val reduced = saved.copy(reports = false).copy(reports = true).pending
        assertFalse(ManagedGrant.CAPTURE in reduced || ManagedGrant.PROTECTION in reduced)
        val active = saved.copy(localAccess = true).withManagedChoices(saved.pending - ManagedGrant.REBOOT)
        assertTrue(active.remoteUpdates && active.commands && active.capture && active.localAccess)
        assertTrue(active.remoteAudio && active.remoteDisplay && active.remoteProtection)
        assertTrue(active.manageApps && active.localApps && active.overnight)
        assertFalse(active.remoteReboot || active.beta)
        assertTrue(active.pending.isEmpty())
        assertNull(active.deliveryRoute("wifi:Guest"))
        val revoked = active.copy(localAccess = false)
        assertFalse(revoked.copy(localAccess = true).controlsEnabled)
        assertFalse(revoked.capture || revoked.remoteProtection || revoked.manageApps || revoked.localApps)
    }

    @Test fun localApprovalUsesOnlyChoicesSavedInTheFirstReview() {
        val local = fresh.copy(dashboard = checkNotNull(Dashboard.forSetup("http://192.168.1.25/")),
            network = HomeNetwork.wifi("Lab"))
        val tablet = review(local)
        for (id in listOf(R.id.setupMessages, R.id.setupOvernight, R.id.remoteDisplay,
            R.id.remoteProtection, R.id.remoteApps)) tablet.findViewById<CheckBox>(id).performClick()
        tablet.findViewById<View>(R.id.next).performClick()
        val saved = checkNotNull(store.read())
        assertFalse(saved.overnight || options.any(saved))
        assertEquals(ManagedGrant.entries.toSet() - setOf(ManagedGrant.DISPLAY,
            ManagedGrant.PROTECTION, ManagedGrant.APPS), saved.pending)
        val active = saved.copy(localAccess = true).withManagedChoices(saved.pending)
        store.save(active)
        val restored = checkNotNull(store.read())
        assertTrue(restored.remoteAudio && restored.remoteUpdates && restored.commands && restored.capture)
        assertFalse(restored.remoteDisplay || restored.remoteProtection || restored.manageApps ||
            restored.overnight || options.enabled(restored, "messages"))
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
