package com.smartqasa.view

import android.app.Activity
import android.app.role.RoleManager
import android.content.ComponentName
import android.content.DialogInterface
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.os.Looper
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.ViewModelProvider
import com.smartqasa.view.connection.SetupState
import com.smartqasa.view.connection.Step
import com.smartqasa.view.connection.offerKioskHome
import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.core.DisplayMode
import com.smartqasa.view.kiosk.HomeApp
import org.junit.Assume.assumeTrue
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import org.robolectric.util.ReflectionHelpers
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37])
class KioskHomeSetupTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val alias get() = ComponentName(app, app.packageName + ".Home")
    private val config = Configuration(checkNotNull(Dashboard.forSetup("https://home.example.org/")),
        DisplayMode(Product.kiosk), credential = "sealed")
    private val MainActivity.draft get() = ViewModelProvider(this)[SetupState::class.java]
    private val MainActivity.home get() = ReflectionHelpers.getField<HomeApp>(this, "homeApp")
    private fun MainActivity.offer(ready: Boolean = true) = draft.offerKioskHome(this, home, ready)

    private fun complete(): MainActivity {
        shadowOf(app.getSystemService(ConnectivityManager::class.java)).setActiveNetworkInfo(null)
        val screen = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        screen.draft.result = config
        screen.draft.go(Step.DONE)
        return screen
    }

    private fun click(button: Int) {
        (ShadowDialog.getLatestDialog() as AlertDialog).getButton(button).performClick()
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test fun onlyTheFirstSuccessfulPlayKioskSetupOffersHome() {
        val screen = complete()
        assertEquals(BuildConfig.FLAVOR == "kiosk", screen.draft.homeOfferPending)
        assertFalse(screen.home.offered)
        screen.draft.result = config
        screen.draft.go(Step.DONE)
        assertFalse(screen.draft.homeOfferPending)
    }

    @Test fun waitsForTheDashboardAndDecliningDoesNotRepeatOrEnableTheLauncher() {
        assumeTrue(BuildConfig.FLAVOR == "kiosk")
        val screen = complete()
        assertTrue(screen.offer(ready = false))
        assertTrue(screen.draft.homeOfferPending)
        assertTrue(screen.offer())
        click(DialogInterface.BUTTON_NEGATIVE)
        assertFalse(screen.offer())
        assertFalse(screen.home.offered)
    }

    @Test fun skipsThePromptWhenAlreadyHome() {
        assumeTrue(BuildConfig.FLAVOR == "kiosk")
        val screen = complete()
        app.packageManager.setComponentEnabledSetting(alias, PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
            PackageManager.DONT_KILL_APP)
        shadowOf(screen.getSystemService(RoleManager::class.java)).apply {
            addAvailableRole(RoleManager.ROLE_HOME)
            addHeldRole(RoleManager.ROLE_HOME)
        }
        assertTrue(screen.home.isCurrent())
        assertFalse(screen.offer())
        assertFalse(screen.draft.homeOfferPending)
    }

    @Test fun choosingOpensAndroidOnceAndCancelingKeepsThePreviousHome() {
        assumeTrue(BuildConfig.FLAVOR == "kiosk")
        val screen = complete()
        val roles = screen.getSystemService(RoleManager::class.java)
        shadowOf(roles).addAvailableRole(RoleManager.ROLE_HOME)
        assertTrue(screen.offer())
        click(DialogInterface.BUTTON_POSITIVE)
        val intent = shadowOf(screen).nextStartedActivityForResult.intent
        assertEquals(roles.createRequestRoleIntent(RoleManager.ROLE_HOME).action, intent.action)
        shadowOf(screen).receiveResult(intent, Activity.RESULT_CANCELED, Intent())
        assertFalse(screen.home.offered)
        assertFalse(screen.offer())
    }
}
