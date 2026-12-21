package com.smartqasa.view

import android.Manifest
import android.content.DialogInterface
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.view.View
import android.widget.CheckBox
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.ViewModelProvider
import com.smartqasa.view.connection.SetupState
import com.smartqasa.view.connection.Step
import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.core.DisplayMode
import com.smartqasa.view.core.HomeNetwork
import com.smartqasa.view.mobile.AlertOptions
import org.junit.Before
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowNetworkCapabilities
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31, 37])
class InitialAccessTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val store get() = SettingsStore(app)
    private val alerts get() = AlertOptions(app)
    private val manager get() = app.getSystemService(ConnectivityManager::class.java)
    private val site = checkNotNull(Dashboard.forSetup("https://home.example.org"))
    private val local = checkNotNull(Dashboard.forSetup("http://127.0.0.1:8123"))
    private val tabletIds = listOf(R.id.remoteDisplay, R.id.remoteAudio, R.id.maintenance, R.id.dashboardCapture)
    private val MainActivity.draft get() = ViewModelProvider(this)[SetupState::class.java]
    private fun MainActivity.box(id: Int) = checkNotNull(findViewById<CheckBox>(id))

    @Before fun permissions() {
        if (Build.VERSION.SDK_INT < 33)
            shadowOf(app).grantPermissions(app.packageName + ".DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
        if (Build.VERSION.SDK_INT >= 37) shadowOf(app).grantPermissions(Manifest.permission.ACCESS_LOCAL_NETWORK)
    }

    private fun naming(home: Dashboard = site): MainActivity {
        shadowOf(manager).setActiveNetworkInfo(null)
        return Robolectric.buildActivity(MainActivity::class.java).setup().get().apply {
            draft.site = home
            draft.go(Step.NAME)
        }
    }

    // Replace only server enrollment. Exercise the actual naming UI, setup completion and storage.
    private fun MainActivity.register(): Configuration {
        val home = checkNotNull(draft.site)
        draft.result = Configuration(home, checkNotNull(draft.mode), "fixture",
            if (home.usesHttp) HomeNetwork.ETHERNET else null, installId = "new", reports = draft.reports)
        draft.go(Step.DONE)
        return checkNotNull(store.read())
    }

    @Test fun firstRegistrationOffersOnlySupportedChoicesAndSavesThem() {
        val screen = naming()
        for (id in listOf(R.id.setupMessages, R.id.findPhone, R.id.reports) + tabletIds) {
            if (id in tabletIds && !Product.kiosk) assertNull(screen.findViewById<View>(id))
            else assertTrue(screen.box(id).isEnabled && screen.box(id).isChecked)
        }
        for (id in listOf(R.id.remoteProtection, R.id.remoteReboot, R.id.remoteUpdates, R.id.setupOvernight))
            assertNull(screen.findViewById<View>(id))
        assertNull(store.read())
        val saved = screen.register()
        assertTrue(saved.reports && alerts.enabled(saved, "messages") && alerts.enabled(saved, "find"))
        for (flag in listOf(saved.remoteDisplay, saved.remoteAudio, saved.commands, saved.capture))
            assertEquals(Product.kiosk, flag)
        assertFalse(saved.remoteReboot || saved.remoteProtection || saved.manageApps || saved.remoteUpdates ||
            saved.overnight || saved.shareLocation || saved.localAccess)
        assertTrue(alerts.takeInitialPermission(saved))
        assertFalse(alerts.takeInitialPermission(saved) || alerts.takeOffer(saved))
    }

    @Test fun deniedNotificationsOfferAPathToEnableMessagesWithoutFinder() {
        shadowOf(app.getSystemService(android.app.NotificationManager::class.java)).setNotificationsEnabled(false)
        val screen = naming()
        screen.box(R.id.findPhone).performClick()
        val saved = screen.register()
        assertTrue(alerts.enabled(saved, "messages"))
        assertFalse(alerts.permitted() || alerts.enabled(saved, "find"))
        if (Product.kiosk) screen.unlockSettings() else screen.openPhoneDrawer()
        chooseSetting(R.id.openSettings, R.id.messageSettings)
        assertTrue(settingsPage().findViewById<View>(R.id.finderPermission).isShown)
    }

    @Test fun decliningAndRevisitingChoicesNeverRestoresCaptureOrAlerts() {
        val screen = naming()
        for (id in listOf(R.id.setupMessages, R.id.findPhone, R.id.reports)) screen.box(id).performClick()
        if (Product.kiosk) {
            val capture = screen.box(R.id.dashboardCapture)
            assertFalse(capture.isEnabled || capture.isChecked)
            screen.box(R.id.reports).performClick()
            assertTrue(capture.isEnabled && !capture.isChecked)
            for (id in tabletIds - R.id.dashboardCapture) screen.box(id).performClick()
        }
        screen.draft.go(Step.NAME)
        assertFalse(screen.box(R.id.setupMessages).isChecked || screen.box(R.id.findPhone).isChecked)
        val saved = screen.register()
        assertFalse(saved.controlsEnabled || saved.capture || alerts.any(saved) || alerts.takeInitialPermission(saved))
    }

    @Test fun localControlsAndFinderWaitForSeparateHttpApproval() {
        val original = manager.activeNetworkInfo
        val screen = naming(local)
        val waiting = screen.register()
        val grants = mutableSetOf(ManagedGrant.FINDER)
        if (Product.kiosk) grants += listOf(ManagedGrant.DISPLAY, ManagedGrant.VOLUME,
            ManagedGrant.MAINTENANCE, ManagedGrant.CAPTURE)
        assertEquals(grants, waiting.pending)
        assertTrue(waiting.foregroundTextOnly && alerts.enabled(waiting, "messages"))
        assertFalse(waiting.controlsEnabled || waiting.localAccess || alerts.enabled(waiting, "find"))
        assertFalse(waiting.withManagedChoices(grants).controlsEnabled)
        assertTrue(waiting.copy(installId = "replacement").pending.isEmpty())

        shadowOf(manager).setActiveNetworkInfo(original)
        val caps = ShadowNetworkCapabilities.newInstance()
        shadowOf(caps).addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
        shadowOf(manager).setNetworkCapabilities(checkNotNull(manager.activeNetwork), caps)
        if (Product.kiosk) screen.unlockSettings() else screen.openPhoneDrawer()
        chooseSetting(R.id.openSettings, R.id.messageSettings, R.id.localAccess)
        assertFalse(checkNotNull(store.read()).localAccess)
        (ShadowDialog.getLatestDialog() as AlertDialog).getButton(DialogInterface.BUTTON_POSITIVE).performClick()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        val approved = checkNotNull(store.read())
        assertTrue(approved.localAccess && approved.pending.isEmpty() && alerts.enabled(approved, "find"))
        for (flag in listOf(approved.remoteDisplay, approved.remoteAudio, approved.commands, approved.capture))
            assertEquals(Product.kiosk, flag)
        assertFalse(approved.remoteReboot || approved.remoteProtection || approved.manageApps || approved.remoteUpdates)
    }

    @Test fun existingInstallAndLaterRegistrationKeepPriorOffChoices() {
        val old = Configuration(site, DisplayMode(kiosk = Product.kiosk), "fixture", installId = "old")
        store.save(old)
        val screen = naming()
        assertNull(screen.findViewById<View>(R.id.setupMessages))
        screen.draft.pair(old.copy(installId = null))
        for (id in tabletIds + listOf(R.id.setupMessages, R.id.findPhone)) assertNull(screen.findViewById<View>(id))
        assertFalse(screen.box(R.id.reports).isChecked)
        val saved = screen.register()
        assertEquals("new", saved.installId)
        assertFalse(saved.reports || saved.controlsEnabled || alerts.any(saved) || alerts.takeInitialPermission(saved))
        assertTrue(saved.pending.isEmpty())
    }
}
