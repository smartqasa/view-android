package com.smartqasa.view

import android.Manifest
import android.app.NotificationManager
import android.app.job.JobScheduler
import android.location.Location
import android.os.SystemClock
import android.view.View
import androidx.lifecycle.ViewModelProvider
import com.smartqasa.view.connection.Grant
import com.smartqasa.view.connection.Registration
import com.smartqasa.view.connection.SetupState
import com.smartqasa.view.connection.Step
import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.core.DisplayMode
import com.smartqasa.view.core.HomeNetwork
import com.smartqasa.view.kiosk.notificationOffer
import com.smartqasa.view.mobile.AlertOptions
import com.smartqasa.view.mobile.LocationJob
import com.smartqasa.view.mobile.LocationSharing
import org.json.JSONObject
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37])
class CompanionSetupTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val home = checkNotNull(Dashboard.forSetup("http://homeassistant.local:8123"))
    private val wifi = checkNotNull(HomeNetwork.wifi("Test network"))
    private val saved = Configuration(home, DisplayMode(), "sealed", wifi, installId = "hook")
    private fun MainActivity.tap(id: Int) = findViewById<View>(id).performClick()
    private val MainActivity.draft get() = ViewModelProvider(this)[SetupState::class.java]
    private fun setup(kiosk: Boolean = false, offeredLink: String? = null, optOut: Boolean = false): MainActivity {
        val screen = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val draft = screen.draft
        draft.mode = DisplayMode(kiosk)
        draft.site = home
        draft.grant = Grant("test", "test", 120)
        draft.registered(Registration("fixture", offeredLink)) { _, _ -> error("Unexpected shortcut") }
        assertEquals(Step.LOCAL, draft.step)
        if (offeredLink != null) {
            val option = screen.findViewById<android.widget.CheckBox>(R.id.useCloud)
            assertEquals(!Product.kiosk && !kiosk, option.isChecked)
            if (optOut && option.isChecked) option.performClick()
        }
        assertNull(shadowOf(screen).lastRequestedPermission)
        screen.tap(R.id.next)
        assertEquals(Step.LOCATION, draft.step)
        assertNull(shadowOf(screen).lastRequestedPermission)
        return screen
    }

    @Test fun bothModesCanSkipLocationWithoutLosingRegistrationOrSecurityChoices() {
        for (kiosk in listOf(false, true)) {
            val screen = setup(kiosk)
            screen.tap(R.id.skipLocation)
            assertEquals(Step.SECURITY, screen.draft.step)
            assertFalse(screen.draft.shareLocation)
            assertEquals("fixture", screen.draft.installId)
            assertNull(shadowOf(screen).lastRequestedPermission)
            assertNotNull(screen.findViewById<View>(R.id.mostSecure))
            assertNotNull(screen.findViewById<View>(R.id.lessSecure))
        }
    }

    @Test fun locationRequiresExplicitConsentAndIncrementalPermissions() {
        shadowOf(app).denyPermissions(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION,
            Manifest.permission.ACCESS_BACKGROUND_LOCATION)
        val screen = setup()
        screen.tap(R.id.shareLocation)
        assertEquals(setOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION),
            shadowOf(screen).lastRequestedPermission.requestedPermissions.toSet())
        assertFalse(screen.draft.shareLocation)
        assertNull(SettingsStore(app).read())
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_COARSE_LOCATION)
        val foreground = setup()
        foreground.tap(R.id.shareLocation)
        assertEquals(Step.BACKGROUND, foreground.draft.step)
        assertNull(shadowOf(foreground).lastRequestedPermission)
        foreground.tap(R.id.skipBackground)
        assertEquals(Step.SECURITY, foreground.draft.step)
        assertTrue(foreground.draft.shareLocation)
        val background = setup()
        background.tap(R.id.shareLocation)
        background.tap(R.id.allowBackground)
        assertEquals(listOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION),
            shadowOf(background).lastRequestedPermission.requestedPermissions.toList())
    }

    @Test fun initialSetupOffersTheCustomDomainFromHomeAssistantCloud() {
        val link = "https://house.example.org"
        val screen = setup(kiosk = Product.kiosk, offeredLink = link)
        assertEquals(link, screen.draft.remote)
        assertEquals(!Product.kiosk, screen.draft.auto)
        assertNull(SettingsStore(app).read())
    }

    @Test fun anUnapprovedCloudOfferDoesNotHideThePausedLocationWarning() {
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_BACKGROUND_LOCATION)
        val screen = setup(offeredLink = "https://demo.ui.nabu.casa", optOut = true)
        screen.tap(R.id.shareLocation)
        assertEquals(Step.SECURITY, screen.draft.step)
        screen.tap(R.id.lessSecure)
        val views = arrayListOf<View>()
        screen.window.decorView.findViewsWithText(views, screen.getString(R.string.location_paused),
            View.FIND_VIEWS_WITH_TEXT)
        assertEquals(View.VISIBLE, views.single().visibility)
        screen.tap(R.id.mostSecure)
        assertEquals(View.GONE, views.single().visibility)
    }

    @Test fun stoppingSharingCancelsJobsAndPermissionAloneNeverEnablesReporting() {
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_COARSE_LOCATION,
            Manifest.permission.ACCESS_BACKGROUND_LOCATION)
        val jobs = app.getSystemService(JobScheduler::class.java)
        fun scheduled() = jobs.allPendingJobs.any { it.service.className == LocationJob::class.java.name }
        LocationSharing.schedule(app, saved)
        assertFalse(scheduled())
        assertNull(LocationSharing.destination(saved, wifi))
        val enabled = saved.copy(shareLocation = true)
        LocationSharing.schedule(app, enabled)
        assertTrue(scheduled())
        assertEquals(home, LocationSharing.destination(enabled, wifi))
        assertNull(LocationSharing.destination(enabled, "wifi:Other"))
        val unrestricted = enabled.copy(network = HomeNetwork.LESS_SECURE)
        assertNull(LocationSharing.destination(unrestricted, null))
        LocationSharing.schedule(app, unrestricted)
        assertFalse(scheduled())
        LocationSharing.schedule(app, enabled)
        assertTrue(scheduled())
        assertNull(LocationSharing.destination(enabled.copy(credential = ""), wifi))
        val linked = Configuration(home, DisplayMode(), "token", wifi, "https://demo.ui.nabu.casa", "hook",
            shareLocation = true)
        assertEquals(linked.remote, LocationSharing.destination(linked, wifi)?.origin)
        val state = SetupState()
        state.start(enabled, locationOnly = true)
        state.afterLocation(false) { _, _ -> error("Unexpected registration") }
        val updated = assertNotNull(state.result)
        assertFalse(updated.shareLocation)
        assertEquals(enabled.installId, updated.installId)
        LocationSharing.schedule(app, updated)
        assertFalse(scheduled())
        shadowOf(app).denyPermissions(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
        LocationSharing.schedule(app, enabled)
        assertFalse(scheduled())
    }

    @Test fun freshLocationsUseTheHomeAssistantFormatWithoutExtraSensorsOrHistory() {
        val fix = Location("test").apply {
            latitude = 12.34
            longitude = 56.78
            elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
        }
        assertNull(LocationSharing.payload(fix))
        fix.accuracy = 50f
        val body = assertNotNull(LocationSharing.payload(fix))
        assertEquals(4, body.length())
        java.time.Instant.parse(body.getString("timestamp"))
        assertEquals(12.34, body.getDouble("latitude"))
        assertEquals(56.78, body.getDouble("longitude"))
        assertEquals(50, body.getInt("accuracy"))
        fix.elapsedRealtimeNanos -= 121_000_000_000L
        assertNull(LocationSharing.payload(fix))
    }

    @Test fun notificationOfferIsBoundToRegistrationAndDecliningDoesNotRequestPermissionOrRepeat() {
        val external = checkNotNull(Dashboard.forSetup("https://example.org"))
        val account = saved.copy(dashboard = external, network = null)
        val options = AlertOptions(app)
        options.offerAfterLoad(account)
        assertFalse(options.takeOffer(account.copy(installId = "other")))
        val screen = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        assertNull(shadowOf(screen).lastRequestedPermission)
        screen.notificationOffer(account) { error("Declining should not ask Android for permission") }
        val sheet = ShadowDialog.getLatestDialog()
        assertTrue(sheet.isShowing)
        sheet.findViewById<View>(R.id.skipNotifications).performClick()
        assertFalse(sheet.isShowing)
        assertNull(shadowOf(screen).lastRequestedPermission)
        assertFalse(options.any(account))
        assertFalse(options.takeOffer(account))
    }

    @Test fun localNotificationsNeverExecuteCommandsOrTriggerFinder() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val options = AlertOptions(app)
        val manager = app.getSystemService(NotificationManager::class.java)
        options.set(saved, "messages", true)
        val before = manager.activeNotifications.size
        for (message in listOf("view_maintenance", "view_find_phone", "command_volume_level", "command_reboot")) {
            options.localMessage(saved, JSONObject().put("kind", "command").put("message", message))
        }
        assertEquals(before, manager.activeNotifications.size)
        options.localMessage(saved, JSONObject().put("kind", "notification").put("message", "Door opened"))
        assertEquals(before + 1, manager.activeNotifications.size)
        assertFalse(options.enabled(saved, "find"))
    }
}
