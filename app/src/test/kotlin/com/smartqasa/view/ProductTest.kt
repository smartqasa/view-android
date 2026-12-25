package com.smartqasa.view

import android.content.Context
import com.smartqasa.view.connection.SetupState
import com.smartqasa.view.connection.Step
import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.core.DisplayMode
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37])
class ProductTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val home = checkNotNull(Dashboard.forSetup("https://home.example.org/"))
    private val next = checkNotNull(Dashboard.forSetup("https://other.example.org/"))
    private fun prefs(name: String) = app.getSharedPreferences(name, Context.MODE_PRIVATE)

    @Test fun installedProductKeepsItsApprovedCapabilities() {
        // Independent of the generator so a policy or source selection change needs review.
        assertEquals(BuildConfig.FLAVOR in setOf("kiosk", "managed"), Product.kiosk)
        assertEquals(BuildConfig.FLAVOR == "managed", Product.managed)
    }

    @Test fun launcherWelcomeAndSettingsNameTheSameProduct() {
        val name = when (BuildConfig.FLAVOR) {
            "personal" -> "View"
            "kiosk" -> "View Kiosk"
            "managed" -> "View Managed"
            else -> error("Unknown product")
        }
        assertEquals(name, app.applicationInfo.loadLabel(app.packageManager).toString())
        assertEquals(name, app.getString(R.string.welcome))
        assertEquals(name, app.getString(R.string.brand))
        assertEquals("$name accessibility volume", app.getString(R.string.volume_service))
        assertTrue(app.getString(R.string.clear_title, name).contains(name))
        assertTrue(app.getString(R.string.clear_failed, name).contains(name))
        assertEquals("$name ${BuildConfig.VERSION_NAME}",
            app.getString(R.string.settings_version, app.getString(R.string.app_name), BuildConfig.VERSION_NAME))
        if (Product.managed) assertEquals(name, app.getString(R.string.owner_active))
        if (Product.kiosk) assertTrue(app.getString(R.string.use_home).contains(name))
    }

    @Test fun freshInstallAndNewHomeUseTheInstalledProduct() {
        assertEquals(if (BuildConfig.FLAVOR == "kiosk") "com.smartqasa.view.kiosk" else "com.smartqasa.view",
            BuildConfig.APPLICATION_ID)
        val store = SettingsStore(app)
        val setup = SetupState().apply { start(null, kiosk = store.profile()) }
        assertEquals(Step.WELCOME, setup.step)
        assertEquals(Product.kiosk, setup.mode?.kiosk)
        val registered = Configuration(home, DisplayMode(kiosk = Product.kiosk), "session", installId = "id")
        assertFalse(store.firstManagedSetup(registered))
        assertFalse(registered.controlsEnabled || registered.remoteReboot || registered.remoteUpdates)
        assertTrue(registered.pending.isEmpty())
        store.save(Configuration(home, DisplayMode(kiosk = Product.kiosk)))
        store.save(Configuration(next, DisplayMode(kiosk = !Product.kiosk)))
        assertEquals(Product.kiosk, SettingsStore(app).read()?.display?.kiosk)
    }

    @Test fun upgradeKeepsBothLegacyConfigurationsEvenAfterSignOut() {
        for (previous in listOf(true, false)) {
            prefs("installation").edit().clear().commit()
            prefs("view").edit().clear().putString("address", home.url).putBoolean("kiosk", previous)
                .putString("installId", "existing").putString("credential", "existing")
                .putBoolean("remoteAudio", true).putBoolean("remoteUpdates", true).commit()
            val old = checkNotNull(SettingsStore(app).read())
            assertEquals(previous, old.display.kiosk)
            assertTrue(old.registered)
            assertFalse(SettingsStore(app).firstManagedSetup(old))
            assertEquals(previous && Product.kiosk, old.remoteAudio)
            assertEquals(previous && Product.managed, old.remoteUpdates)
            prefs("view").edit().clear().commit()
            val restart = SettingsStore(app)
            assertNull(restart.read())
            val reconnect = SetupState().apply { start(null, kiosk = restart.profile()) }
            assertEquals(previous, reconnect.mode?.kiosk)
            restart.save(Configuration(next, DisplayMode(kiosk = !previous)))
            assertEquals(previous, SettingsStore(app).read()?.display?.kiosk)
        }
        // Android removes both stores on uninstall.
        prefs("view").edit().clear().commit()
        prefs("installation").edit().clear().commit()
        assertEquals(Product.kiosk, SettingsStore(app).profile())
    }

    @Test fun changingGrantIdentityOrRevokingStatusCannotAuthorizeAnAndroidLock() {
        val active = Configuration(home, DisplayMode(kiosk = true), credential = "one", installId = "tablet",
            reports = true, commands = true, remoteProtection = true)
        assertEquals(Product.managed, active.remoteProtection)
        assertFalse(active.copy(remoteProtection = false).remoteProtection)
        assertFalse(active.copy(installId = "another").remoteProtection)
        assertFalse(active.copy(credential = "two").remoteProtection)
        assertFalse(active.copy(network = "changed").remoteProtection)
        assertFalse(active.copy(dashboard = next).remoteProtection)
        assertFalse(active.copy(reports = false).copy(reports = true).remoteProtection)
        assertFalse(active.copy(display = DisplayMode(kiosk = false)).remoteProtection)
        val store = SettingsStore(app)
        store.save(active)
        store.revoke("tablet")
        assertFalse(checkNotNull(store.read()).remoteProtection)
    }
}
