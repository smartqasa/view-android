package com.smartqasa.view

import android.app.KeyguardManager
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration as DeviceConfiguration
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Bundle
import android.os.Handler
import android.os.PowerManager
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.webkit.CookieManager
import android.webkit.WebView
import android.widget.Toast
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.core.view.WindowCompat
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.Lifecycle
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.smartqasa.view.browser.readAndroidSettingsAccess
import com.smartqasa.view.browser.DashboardClient
import com.smartqasa.view.browser.DashboardSurface
import com.smartqasa.view.browser.PortalPower
import com.smartqasa.view.browser.OfflinePanel
import com.smartqasa.view.browser.Problem
import com.smartqasa.view.browser.BrowserRecovery
import com.smartqasa.view.connection.FrontendAuth
import com.smartqasa.view.connection.Onboarding
import com.smartqasa.view.connection.SetupState
import com.smartqasa.view.connection.offerKioskHome
import com.smartqasa.view.connection.Session
import com.smartqasa.view.assist.Assist
import com.smartqasa.view.assist.PortalVoice
import com.smartqasa.view.browser.CameraTalk
import com.smartqasa.view.browser.CameraChime
import com.smartqasa.view.mobile.CameraPopup
import com.smartqasa.view.mobile.Delivery
import com.smartqasa.view.mobile.AlertOptions
import com.smartqasa.view.mobile.DashboardCapture
import com.smartqasa.view.mobile.LocationSharing
import com.smartqasa.view.mobile.AlertService
import com.smartqasa.view.mobile.Command
import com.smartqasa.view.mobile.Outcome
import com.smartqasa.view.mobile.Request
import com.smartqasa.view.mobile.RestartRecovery
import com.smartqasa.view.mobile.ViewClient
import com.smartqasa.view.mobile.ManagedDevice
import com.smartqasa.view.connection.HomeRoutes
import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.databinding.ActivityMainBinding
import com.smartqasa.view.discovery.canReachLocalHomes
import com.smartqasa.view.kiosk.HomeApp
import com.smartqasa.view.kiosk.PortalAlarm
import com.smartqasa.view.kiosk.KioskController
import com.smartqasa.view.kiosk.KioskScreen
import com.smartqasa.view.kiosk.Controls
import com.smartqasa.view.kiosk.Protection
import com.smartqasa.view.kiosk.RecoveryReceiver
import com.smartqasa.view.kiosk.TabletPower
import com.smartqasa.view.updates.Distribution

class MainActivity : AppCompatActivity() {
    internal val appLock = AppLock(this)
    private var lockScreen = false
    private var networkWatching = false
    private lateinit var ui: ActivityMainBinding
    private lateinit var kiosk: KioskController
    private lateinit var screen: KioskScreen
    private lateinit var protection: Protection
    private lateinit var device: Controls
    // Only a foreground settings session may return from a nested setup page.
    private var returnToSettings: (() -> Unit)? = null
    private var returnAfterNetwork = false
    private var restoreDashboard = false
    // Only carry the Portal destination through this home's automatic retries.
    // Never save a WebView URL (which may contain credentials or transient state).
    private var retryPortal = false
    private var missingDashboard: RestartRecovery? = null
    private var notificationPage: NotificationNavigation.Tap? = null
    private var cornerTaps = 0
    private var lastTap = 0L
    private val recovery = BrowserRecovery(
        active = { !setup.active &&
            lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) },
        watchRenderer = { inKiosk && protection.recovery },
        retry = ::loadHome, failed = { showProblem(Problem.WEBVIEW) },
    )
    private val store by lazy { SettingsStore(this) }
    private val registrationChanged = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        val id = config?.installId
        if (id != null && key == "removed:$id" && store.revoked(id)) {
            val saved = store.read()
            if (saved != null && saved.installId == null) {
                capture.invalidate()
                client.stop()
                device.close()
                config = saved
                store.save(saved)
                AlertOptions(this).clear()
                LocationSharing.schedule(this, saved)
                AlertService.sync(this, saved)
                Toast.makeText(this, R.string.view_removed, Toast.LENGTH_LONG).show()
            }
        }
    }
    private var config: Configuration? = null
    private var web: WebView? = null
    private var authenticatedPage: WebView? = null
    @Volatile private var surface: DashboardSurface? = null
    private var offlinePanel: OfflinePanel? = null
    private val showingOffline get() = ui.problem.isVisible && offlinePanel?.isVisible == true
    private val slowLoad = Runnable {
        if (!setup.active && ui.loading.isVisible && web != null) showOffline(true)
    }
    private var startedAt = 0L
    private val delayedOffline = Runnable {
        if (!setup.active && (issue == Problem.SERVER || issue == Problem.OFFLINE)) showOffline(false)
    }
    private var wakeGesture = false
    private val inKiosk get() = config?.display?.kiosk == true
    private val power = TabletPower(this, changed = { surface?.powerChanged() }) {
        inKiosk && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
            !setup.active && !device.showing && !protection.pin.showing && !screen.covered &&
            (showingOffline || surface?.dashboardVisible == true)
    }
    private val timeout = Runnable { showProblem(Problem.SERVER) }
    private val draft by viewModels<SetupState>()
    private lateinit var setup: Onboarding
    private var issue: Problem? = null
    private var selected: Dashboard? = null
    private var attemptedOrigin: String? = null
    private val assist = Assist(this)
    private val portalVoice = PortalVoice(this)
    private val cameraTalk = CameraTalk(this)
    private val cameraChime = CameraChime(this)
    internal val routes by lazy { HomeRoutes(this, lifecycle) }
    private val capture = DashboardCapture(this) {
        val saved = config
        val site = selected
        web?.takeIf { inKiosk && saved?.capture == true && site != null &&
            routes.resolve(saved)?.origin == site.origin && !ui.loading.isVisible && issue == null &&
            !showingOffline && surface?.engaged != true &&
            !screen.covered && !setup.active && !device.showing && !protection.pin.showing &&
            Dashboard.parse(it.url.orEmpty())?.origin == site.origin }
    }
    private val client by lazy {
        ViewClient(this, routes, ::maintenance, ::maintenanceFocused, capture, { protection.lock },
            { screen.dashboardBrightness }, {
                if (screen.state == "Blank") "Blank" else if (surface?.engaged == true) "Screensaver" else "Dashboard"
            }, portal = { surface })
    }
    private val watcher = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = recheck()
        override fun onLinkPropertiesChanged(network: Network, properties: LinkProperties) = recheck()
        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) = recheck()
        override fun onLost(network: Network) = recheck()
        private fun recheck() {
            runOnUiThread {
                if (!isFinishing && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) checkRoute()
            }
        }
    }
    private val homeApp = HomeApp(this) { protection.startOnBoot = false }

    private fun updatePhoneOrientation(configuration: DeviceConfiguration) {
        if (Product.kiosk) return
        // The shortest width stays stable on rotation but changes when a foldable opens.
        val phone = configuration.smallestScreenWidthDp in 1..599 && !isInMultiWindowMode
        val target = if (phone) ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            else ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        if (requestedOrientation != target) requestedOrientation = target
    }

    override fun onConfigurationChanged(newConfig: DeviceConfiguration) {
        super.onConfigurationChanged(newConfig)
        updatePhoneOrientation(newConfig)
    }

    override fun onCreate(state: Bundle?) {
        installSplashScreen()
        super.onCreate(state)
        lockScreen = appLock.onCreate(state == null)
        if (lockScreen) return
        updatePhoneOrientation(resources.configuration)
        val canvas = getColor(R.color.canvas)
        val bars = if (resources.getBoolean(R.bool.light_surface)) {
            SystemBarStyle.light(canvas, getColor(R.color.night_canvas))
        } else SystemBarStyle.dark(canvas)
        enableEdgeToEdge(statusBarStyle = bars, navigationBarStyle = bars)
        ui = ActivityMainBinding.inflate(layoutInflater)
        power.warned = state?.getBoolean("batteryWarned") == true
        kiosk = KioskController(window)
        screen = KioskScreen(this, kiosk, changed = {
            capture.invalidate()
            if (::screen.isInitialized && screen.covered) {
                portalVoice.close()
                cameraTalk.close()
            }
            surface?.refresh()
            power.refresh()
        }, brightnessChanged = {
            if (config?.remoteDisplay == true && config?.reports == true) client.refreshStatus()
        })
        protection = Protection(this, revokeRemote = {
            store.pinChangedWhileSignedOut()
            val sensitive = setOf(ManagedGrant.PROTECTION, ManagedGrant.APPS)
            config?.takeIf { it.remoteProtection || it.manageApps || it.pending.any(sensitive::contains) }?.let {
                updateControls(it.copy(remoteProtection = false, manageApps = false, pending = it.pending - sensitive))
            }
        }) { watchBrowser(); client.refreshStatus() }
        device = Controls(this, screen, { config }, ::updateControls, protection, homeApp,
            maintenance = ::maintenanceSettings,
            dashboard = ::loadHome,
            changeServer = { fromSettings(R.id.dashboardSettings) { setup.start(config) } },
            serverAddress = { id ->
                val home = config
                if (home?.canEditServer == true) {
                    returnAfterNetwork = true
                    fromSettings(R.id.dashboardSettings) { setup.startAddress(home, id) }
                }
            },
            connection = { category ->
                returnAfterNetwork = category != null
                fromSettings(category ?: R.id.openSettings) { setup.start(config, networkOnly = true) }
            },
            location = { fromSettings(R.id.sharingSettings) { setup.start(config, locationOnly = true) } },
            register = { fromSettings(R.id.openSettings) { setup.pair(checkNotNull(config)) } },
            retryRegistration = { startClient() },
            signIn = ::reauthenticate,
            androidSettingsAllowed = ::androidSettingsAllowed,
            reload = { web?.reload() ?: loadHome() })

        androidx.core.view.ViewCompat.addAccessibilityAction(ui.root, getString(R.string.settings)) { _, _ ->
            controls()
            true
        }
        ui.retry.setOnClickListener {
            when {
                issue == Problem.NETWORK && config?.needsSecurityChoice == true -> {
                    fun choose() = setup.start(config, networkOnly = true)
                    if (inKiosk) protection.pin.authorize {
                        if (!setup.active && issue == Problem.NETWORK)
                            fromSettings(R.id.openSettings, ::choose)
                    } else choose()
                }
                issue != Problem.SESSION -> loadHome()
                inKiosk -> protection.pin.authorize(::reauthenticate)
                else -> reauthenticate()
            }
        }
        ui.options.setOnClickListener { controls() }
        ui.awayConnection.setOnClickListener {
            val saved = config ?: return@setOnClickListener
            if (!saved.canEditServer || issue != Problem.NETWORK || setup.active) return@setOnClickListener
            if (!inKiosk) setup.startAddress(saved, R.id.editExternal)
            else protection.pin.authorize {
                if (config === saved && issue == Problem.NETWORK && !setup.active && !screen.covered &&
                    lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                    fromSettings(R.id.dashboardSettings) { setup.startAddress(saved, R.id.editExternal) }
                }
            }
        }
        ui.root.openSettings = ::controls

        ui.root.handleBack(this, { inKiosk }) { openDrawer ->
            val current = web
            when {
                screen.covered -> screen.wake()
                setup.active -> setup.back()
                openDrawer -> controls()
                inKiosk -> Unit
                !showingOffline && current != null && current.canGoBack() -> current.goBack()
                else -> finish()
            }
        }

        store.observe(registrationChanged)
        config = store.read()
        val launch = if (state == null) intent else appLock.takeShortcut()
        if (launch != null) launcherShortcut(launch)
        Distribution.observe(this) { config?.takeUnless { setup.active } }
        homeApp.restore(state, inKiosk)
        setup = Onboarding(this, draft, routes, cancel = { returnToMenu ->
            if (config == null) finish() else {
                val back = returnToSettings.takeIf { returnToMenu }
                returnToSettings = null
                returnAfterNetwork = false
                open(checkNotNull(config))
                if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) back?.invoke()
            }
        }, complete = ::saveAndOpen)
        draft.changed = setup::render
        if (launch != null) notificationPage = notificationTap(launch)
        when {
            setup.active -> setup.render()
            config == null -> setup.start()
            else -> open(requireNotNull(config))
        }
        if (state == null) showLaunchBrand()
    }

    private fun fromSettings(category: Int, start: () -> Unit) {
        notificationPage = null
        returnToSettings = { device.show(category) }
        disposeBrowser()
        hideOffline()
        start()
    }

    private fun closeKioskSettings() {
        returnAfterNetwork = false
        device.close()
        if (returnToSettings != null && setup.active) {
            draft.clear()
            setup.release()
            fitScreen(ui.root)
            restoreDashboard = true
        }
        returnToSettings = null
    }

    override fun onSaveInstanceState(outState: Bundle) {
        if (lockScreen) return super.onSaveInstanceState(outState)
        homeApp.save(outState)
        if (power.warned) outState.putBoolean("batteryWarned", true)
        super.onSaveInstanceState(outState)
    }

    // An external intent can only ask for the foreground UI. Never read a
    // question, pipeline, microphone flag or home from a launcher shortcut.
    private var pendingSettings = false
    private var pendingAssist: Configuration? = null
    private fun launcherShortcut(intent: Intent?) {
        val personal = !Product.kiosk && !inKiosk && config != null
        pendingSettings = personal && intent?.action == Intent.ACTION_APPLICATION_PREFERENCES
        pendingAssist = config?.takeIf {
            personal && intent?.action == Intent.ACTION_ASSIST && intent.data == null &&
                !it.credential.isNullOrBlank() && !getSystemService(KeyguardManager::class.java).isDeviceLocked
        }
    }

    private fun openPendingAssist() {
        val requested = pendingAssist ?: return
        if (config?.sameDelivery(requested) != true || inKiosk || setup.active || device.showing ||
            protection.pin.showing || screen.covered || issue != null || showingOffline ||
            getSystemService(KeyguardManager::class.java).isDeviceLocked) {
            pendingAssist = null
            return
        }
        if (!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) || !hasWindowFocus() ||
            ui.loading.isVisible || web == null || authenticatedPage !== web) return
        pendingAssist = null
        openHomeAssist(null)
    }

    private fun notificationTap(intent: Intent?): NotificationNavigation.Tap? {
        val saved = config ?: return null
        if (setup.active || device.showing || protection.pin.showing || screen.covered) return null
        return NotificationNavigation.tap(this, saved, intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (lockScreen) {
            appLock.remember(intent)
            return
        }
        launcherShortcut(intent)
        if (pendingAssist != null) ui.root.post(::openPendingAssist)
        notificationPage = notificationTap(intent)
        if (notificationPage != null && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) loadHome()
        if (inKiosk && intent.action == Intent.ACTION_MAIN &&
            intent.hasCategory(Intent.CATEGORY_HOME)) {
            dismissLaunchBrand()
            protection.pin.dismiss()
            closeKioskSettings()
            if ((homeApp.offered || restoreDashboard) && !setup.active) loadHome()
        }
    }

    private fun saveAndOpen(saved: Configuration) {
        capture.invalidate()
        val back = returnToSettings.takeIf { returnAfterNetwork }
        returnAfterNetwork = false
        returnToSettings = null
        val enteringKiosk = saved.display.kiosk && !inKiosk
        AlertOptions(this).apply {
            if (saved.credential != "" || saved.installId == null) retainFor(saved)
            if (saved.foregroundTextOnly && config?.deliveryEnabled == true && config?.installId == saved.installId)
                set(saved, "find", false)
        }
        val firstTabletSetup = Product.kiosk && saved.display.kiosk && store.firstSetup(saved)
        if (firstTabletSetup) protection.initializeRecovery()
        store.save(saved)
        draft.homeOfferPending = firstTabletSetup && !Product.managed
        open(store.read() ?: saved)
        if (enteringKiosk) device.offerMotion()
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) back?.invoke()
    }

    private fun reauthenticate() {
        val saved = config ?: return
        if (routes.resolve(saved) == null) return showProblem(Problem.NETWORK)
        disposeBrowser()
        hideOffline()
        setup.start(saved, signInAgain = true)
    }

    private fun open(saved: Configuration) {
        retryPortal = false
        setup.release()
        fitScreen(ui.root)
        if (config?.dashboard?.origin != saved.dashboard.origin || config?.credential != saved.credential)
            screen.forgetBrightness()
        config = saved
        LocationSharing.schedule(this, saved)
        Distribution.schedule(this, saved)
        AlertService.sync(this, saved)
        ui.options.setText(if (inKiosk) R.string.controls else R.string.settings)
        screen.configure(saved.display)
        RecoveryReceiver.watch(this, inKiosk && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
        if (inKiosk && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) protection.resume()
        loadHome()
    }

    private fun loadHome() {
        restoreDashboard = false
        val saved = config ?: return
        disposeBrowser()
        startedAt = SystemClock.elapsedRealtime()
        issue = null
        if (showingOffline) offlinePanel?.connecting(true) else ui.problem.isVisible = false
        val route = routes.resolve(saved)
        val home = if (retryPortal && route?.path == "/" && inKiosk && Product.kiosk)
            route.withPath("/smartqasa-portal") else route
        attemptedOrigin = home?.origin
        if (home == null) {
            if (saved.needsSecurityChoice && !canReachLocalHomes()) return showProblem(Problem.PERMISSION)
            if (!saved.needsSecurityChoice && offline()) return showProblem(Problem.OFFLINE)
            return showProblem(Problem.NETWORK)
        }
        selected = home
        if (home.local && !canReachLocalHomes()) return showProblem(Problem.PERMISSION)
        if (saved.credential?.isEmpty() == true) return showProblem(Problem.SESSION)
        if (offline()) return showProblem(Problem.OFFLINE)
        val view = try {
            WebView(this)
        } catch (_: RuntimeException) {
            return showProblem(Problem.WEBVIEW)
        }
        // DayNight supplies the system color scheme to WebView. Leave dashboard CSS in charge.
        view.setBackgroundColor(getColor(R.color.canvas))
        web = view
        ui.browser.addView(view)
        DashboardClient(
            home, inKiosk, ::offline,
            loading = { started ->
                if (web === view) {
                    ui.root.portal = !started && PortalPower.onPortal(home, view.url)
                    loading(started)
                    if (!started) {
                        observeDashboard(view, saved, home)
                        openPendingAssist()
                    }
                }
            },
            routeChanged = { url ->
                if (web === view) {
                    ui.root.portal = PortalPower.onPortal(home, url)
                    portalVoice.routeChanged(url)
                    if (!ui.root.portal) cameraTalk.close()
                    surface?.routeChanged(url)
                    if (!ui.root.portal) screen.portalBrightness(null, false)
                }
            },
            missingDashboard = { failed ->
                if (web === view && selected == failed) {
                    showProblem(Problem.ADDRESS)
                    missingDashboard = RestartRecovery(saved, failed.origin)
                    startClient()
                }
            },
            problem = { reason ->
                if (web === view) {
                    if (reason == Problem.NETWORK) checkRoute()
                    if (web === view) showProblem(reason)
                }
            },
            external = { if (web === view && !inKiosk) confirmExternal(it) },
            blocked = { Toast.makeText(this, R.string.blocked, Toast.LENGTH_SHORT).show() },
            openApp = { url ->
                val source = view.url
                fun current(): Boolean = inKiosk == Product.kiosk && web === view &&
                    authenticatedPage === view && saved.credential != null && config?.credential == saved.credential &&
                    config?.installId == saved.installId && !setup.active && !showingOffline && issue == null &&
                    !screen.covered && !device.showing && !protection.pin.showing &&
                    lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) && source == view.url &&
                    Dashboard.parse(source.orEmpty())?.origin == home.origin && config?.let {
                        it.permitsAppTap(home, routes.currentFor(it.network))
                    } == true
                if (current() && hasWindowFocus()) {
                    // In particular, a subframe targeting _top cannot supply a top-document gesture.
                    view.evaluateJavascript("""(() => {
                        const h = document.querySelector("home-assistant")?.hass;
                        return h?.user && h.connection?.connected && !document.hidden &&
                            window === window.top && window.__viewTakeAppTap?.();
                    })()""") { proof ->
                        if (current() && hasWindowFocus() && runCatching {
                            org.json.JSONTokener(proof).nextValue() == url
                        }.getOrDefault(false)) device.apps.open(url, ::current)
                    }
                }
            },
            permitted = { routes.resolve(saved)?.origin == home.origin },
        ).attach(view)
        val destination = notificationPage?.takeIf {
            !setup.active && !device.showing && !protection.pin.showing && !screen.covered &&
                store.read()?.sameDelivery(saved) == true
        }?.destination(this, saved, home, routes.currentFor(saved.network))
        notificationPage = null
        if (destination != null) retryPortal = false
        if (saved.credential != null) {
            FrontendAuth.install(view, lifecycleScope, saved, home, routes,
                dashboardLaunch = destination == null,
                current = { web === view && routes.resolve(saved)?.origin == home.origin },
                authenticated = {
                    authenticatedPage = view
                    openPendingAssist()
                },
                problem = ::showProblem,
                showAssist = ::openHomeAssist,
                camera = { action, dispatch ->
                    cameraTalk.request(action, view, home, {
                        val live = config
                        live != null && web === view && selected === home && saved.sameDelivery(live) &&
                            CameraPopup.allowed(live) && Delivery.connected && surface?.talkReady() == true
                    }, dispatch)
                },
                voice = { action, reply, dispatch ->
                    val live = config
                    if (live == null || web !== view || live.credential != saved.credential ||
                        live.installId != saved.installId) reply(false)
                    else portalVoice.request(action, view, Session(routes, live, home), {
                        web === view && authenticatedPage === view && selected === home && config === live &&
                            inKiosk == Product.kiosk && !setup.active && !showingOffline && issue == null &&
                            !ui.loading.isVisible && !screen.covered && !device.showing && !protection.pin.showing &&
                            surface?.engaged == false && !isFinishing && !isDestroyed && !isChangingConfigurations &&
                            lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) && hasWindowFocus() &&
                            view.isShown && view.hasWindowFocus() && getSystemService(PowerManager::class.java).isInteractive &&
                            !getSystemService(KeyguardManager::class.java).isDeviceLocked &&
                            !getSystemService(KeyguardManager::class.java).isKeyguardLocked &&
                            (!home.local || canReachLocalHomes()) && live.permitsAppTap(home, routes.currentFor(live.network))
                    }, reply, dispatch)
                },
                volume = { action, reply ->
                    val panel = surface
                    if (web !== view || panel == null) reply(null)
                    else panel.volume(action, device.levels, reply)
                },
                clock = { action, reply ->
                    val panel = surface
                    if (web !== view || panel == null) reply(false)
                    else panel.clock(action, reply)
                },
                showSettings = {
                    if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) && hasWindowFocus() &&
                        !showingOffline && !screen.covered && !protection.pin.showing &&
                        config?.credential == saved.credential && config?.installId == saved.installId &&
                        Dashboard.parse(view.url.orEmpty())?.origin == home.origin) controls()
                },
                signedOut = {
                    val ended = store.signedOut(saved)
                    if (ended.credential != "") return@install
                    config = ended
                    LocationSharing.schedule(this, ended)
                    AlertService.sync(this, ended)
                    showProblem(Problem.SESSION)
                },
            )
            if (web !== view) return
        }
        loading(true)
        view.loadUrl(if (saved.credential == null) home.url else (destination ?: home).forFrontend())
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) startClient()
    }

    private fun observeDashboard(view: WebView, saved: Configuration, home: Dashboard) {
        if (surface != null) return
        fun trustedPanel(): Boolean {
            val live = config ?: return false
            return web === view && authenticatedPage === view &&
                !setup.active && !showingOffline && inKiosk && live.credential == saved.credential &&
                live.dashboard.origin == saved.dashboard.origin &&
                lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
                PortalPower.approved(live, home, routes.currentFor(live.network)) &&
                (!home.local || canReachLocalHomes())
        }
        fun inForeground() = !screen.covered && !device.showing && !protection.pin.showing &&
            !ui.loading.isVisible && issue == null && hasWindowFocus() && view.isShown &&
            view.hasWindowFocus() && getSystemService(PowerManager::class.java).isInteractive &&
            !getSystemService(KeyguardManager::class.java).isKeyguardLocked
        val page = DashboardSurface(view, lifecycleScope, home,
            current = {
                web === view && !setup.active && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
                    routes.resolve(saved)?.origin == home.origin && (!home.local || canReachLocalHomes())
            },
            motionAllowed = { trustedPanel() && inForeground() && screen.motionApproved },
            dashboardAllowed = {
                trustedPanel() && inForeground() && config?.remoteDisplay == true && config?.installId == saved.installId &&
                    !isFinishing && !isDestroyed && !isChangingConfigurations &&
                    !isInMultiWindowMode && !isInPictureInPictureMode &&
                    !getSystemService(KeyguardManager::class.java).isDeviceLocked
            },
            monitor = screen::monitor,
            cameraDisplayed = cameraTalk::displayed,
            cameraChime = { cameraChime.play() },
            clockPlayer = if (Product.kiosk && inKiosk && !saved.credential.isNullOrEmpty()) PortalAlarm(this) else null,
            audioAllowed = {
                trustedPanel() && inForeground() && !isFinishing && !isDestroyed && !isChangingConfigurations &&
                    !getSystemService(KeyguardManager::class.java).isDeviceLocked
            },
            brightness = { request, active ->
                // The handshake advertises support. Recheck the actual foreground
                // document and network before every change, independently of HA grants.
                if (request == null || !trustedPanel() || !PortalPower.onPortal(home, view.url)) {
                    screen.portalBrightness(null, false)
                } else if (inForeground() && !isFinishing && !isDestroyed && !isChangingConfigurations &&
                    !getSystemService(KeyguardManager::class.java).isDeviceLocked) {
                    screen.portalBrightness(request, active)
                }
            },
            overlayChanged = {
                capture.invalidate()
                if (surface?.engaged == true) {
                    portalVoice.close()
                    cameraTalk.close()
                }
                if (config?.remoteDisplay == true) client.refreshStatus()
            },
            ready = {
                retryPortal = false
                hideOffline()
                offerDashboardOptions()
            },
            failed = { if (web === view) showProblem(Problem.SERVER) },
            availabilityChanged = { ui.root.post(power::refresh) },
            power = if (Product.kiosk && inKiosk && !saved.credential.isNullOrEmpty()) {
                PortalPower(view, home, { power.reading }, ::trustedPanel)
            } else null,
        )
        surface = page
        page.refresh()
    }

    private fun openHomeAssist(pipeline: String?) {
        if (!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) || !hasWindowFocus()) return
        val saved = config ?: return
        val site = selected ?: return
        val page = web ?: return
        if (screen.covered || showingOffline || setup.active || device.showing || protection.pin.showing ||
            issue != null || getSystemService(KeyguardManager::class.java).isDeviceLocked ||
            Dashboard.parse(page.url.orEmpty())?.origin != site.origin || routes.resolve(saved)?.origin != site.origin) return
        portalVoice.close()
        cameraTalk.close()
        if (saved.credential.isNullOrEmpty()) {
            Toast.makeText(this, R.string.reconnect, Toast.LENGTH_LONG).show()
        } else assist.show(Session(routes, saved, site), pipeline)
    }

    private fun startClient() {
        val saved = config ?: return
        val missing = missingDashboard
        if (missing != null) {
            client.stop()
            if (issue != Problem.ADDRESS || setup.active ||
                !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return
            if (missing.allowed(saved, missing.origin, routes.currentFor(saved.network), ManagedDevice(this).isOwner()))
                Delivery.attach(client, missing)
            return
        }
        val site = selected ?: return
        if (web != null && !setup.active) client.start(Session(routes, saved, site))
    }

    private fun maintenanceSettings() {
        val saved = config ?: return
        client.settings(saved) { enabled -> updateControls(saved.copy(commands = enabled)) }
    }

    private fun updateControls(updated: Configuration) {
        val previous = config ?: return
        if (previous.installId != updated.installId || updated.installId?.let(store::revoked) == true) return
        if (previous.manageApps && !previous.sameDelivery(updated)) com.smartqasa.view.mobile.Delivery.withdrawApps()
        if (previous.phoneSensors != updated.phoneSensors || previous.reports && !updated.reports)
            client.invalidateSensors()
        config = updated
        store.save(updated)
        if (previous.display != updated.display) screen.configure(updated.display)
        Distribution.changed(this, previous, updated)
        if (previous.dashboard != updated.dashboard) loadHome()
        else if (previous.localAccess != updated.localAccess || previous.commands != updated.commands ||
            previous.secureReadings != updated.secureReadings ||
            previous.capture != updated.capture || previous.remoteProtection != updated.remoteProtection ||
            previous.reports != updated.reports || previous.remoteAudio != updated.remoteAudio ||
            previous.remoteDisplay != updated.remoteDisplay || previous.manageApps != updated.manageApps ||
            previous.remoteUpdates != updated.remoteUpdates || previous.remoteReboot != updated.remoteReboot) {
            if (web != null || missingDashboard != null) startClient() else AlertService.sync(this, updated)
        } else if (updated.reports && previous.phoneSensors != updated.phoneSensors) {
            // Rebind event listeners and send the new selection before any background sample.
            com.smartqasa.view.mobile.Delivery.messagesChanged()
        }
    }

    /** An unlocked settings drawer owns its own Android window. Never treat a child
     * prompt, PIN entry or a covered dashboard as a focused settings session. */
    private fun maintenanceFocused(command: Command): Boolean {
        if (!device.showing) return hasWindowFocus()
        when (command) {
            Command.BRIGHTNESS, Command.VOLUME, Command.KEEP_AWAKE, Command.BROWSER_RECOVERY,
            Command.OVERNIGHT_ON, Command.OVERNIGHT_OFF -> Unit
            else -> return false
        }
        val page = web ?: return false
        val address = Dashboard.parse(page.url.orEmpty()) ?: return false
        val lock = getSystemService(KeyguardManager::class.java)
        return device.settingsFocused && protection.pin.verifier.enabled && !protection.pin.showing &&
            !isFinishing && !isDestroyed && !isChangingConfigurations && !isInMultiWindowMode &&
            !isInPictureInPictureMode && !lock.isDeviceLocked && !lock.isKeyguardLocked &&
            getSystemService(PowerManager::class.java).isInteractive && !screen.covered &&
            !ui.loading.isVisible && issue == null && authenticatedPage === page && page.isShown &&
            surface?.dashboardVisible == true && address.origin == selected?.origin &&
            !address.path.startsWith("/auth", ignoreCase = true)
    }

    private fun maintenance(request: Request, source: Dashboard): Outcome {
        val saved = config ?: return Outcome.DENIED
        val network = routes.currentFor(saved.network)
        val missing = missingDashboard
        if (missing != null) {
            val lock = getSystemService(KeyguardManager::class.java)
            if (request.command != Command.RESTART || web != null || issue != Problem.ADDRESS ||
                !missing.allowed(saved, source.origin, network, ManagedDevice(this).isOwner()) ||
                device.showing || screen.covered || !ui.problem.isShown || lock.isDeviceLocked || lock.isKeyguardLocked ||
                !getSystemService(PowerManager::class.java).isInteractive || isInMultiWindowMode ||
                isInPictureInPictureMode || isChangingConfigurations || isFinishing || isDestroyed) return Outcome.DENIED
        } else if (web == null) return Outcome.BUSY
        if (!inKiosk || !saved.controlsEnabled || !request.allowed(saved) ||
            !saved.allowsDelivery(network, source) ||
            source.local && !canReachLocalHomes() ||
            setup.active || showingOffline || protection.pin.showing ||
            !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) || !maintenanceFocused(request.command) ||
            saved.route(network)?.origin != (selected?.origin ?: missing?.origin)) return Outcome.DENIED
        val result = when (request.command) {
            Command.RESTART -> {
                val lock = protection.lock
                if (lock.pinned) return Outcome.UNSUPPORTED
                if (protection.locked) {
                    // CLEAR_TASK would remove the protected root. Rebuild View and its
                    // WebView inside the same verified, View-owned lock task instead.
                    if (!lock.remoteReady) return Outcome.UNSUPPORTED
                    recreate()
                } else startActivity(Intent.makeRestartActivityTask(componentName))
                Outcome.REQUESTED
            }
            Command.CLEAR_CACHE -> {
                val page = web ?: return Outcome.BUSY
                page.clearCache(true)
                page.reload()
                Outcome.CLEARED
            }
            Command.REBOOT -> ManagedDevice(this).requestReboot()
            Command.CHECK_UPDATE, Command.UPDATE_VIEW, Command.CHANNEL_STABLE, Command.CHANNEL_BETA,
            Command.OVERNIGHT_ON, Command.OVERNIGHT_OFF ->
                Distribution.command(this, saved, request.command, ::updateControls)
            Command.SCREEN_ON -> {
                screen.wake()
                surface?.requestDashboard()
                if (request.value == 1 && !saved.display.keepAwake)
                    updateControls(saved.copy(display = saved.display.copy(keepAwake = true)))
                Outcome.APPLIED
            }
            Command.SCREEN_OFF -> {
                screen.blank()
                if (screen.covered) Outcome.APPLIED else Outcome.BUSY
            }
            Command.BRIGHTNESS -> device.setBrightness(request.value ?: return Outcome.DENIED)
            Command.KEEP_AWAKE -> {
                updateControls(saved.copy(display = saved.display.copy(keepAwake = request.value == 1)))
                Outcome.APPLIED
            }
            Command.BROWSER_RECOVERY -> {
                screen.prefs.edit().putBoolean("recovery", request.value == 1).apply()
                watchBrowser()
                Outcome.APPLIED
            }
            Command.VOLUME -> device.levels.apply(request.channel ?: return Outcome.DENIED,
                request.value ?: return Outcome.DENIED, steps = request.volumeSteps)
        }
        if (result == Outcome.APPLIED) device.refreshSettings()
        return result
    }

    private fun checkRoute() {
        if (setup.active) return setup.checkRoute()
        val saved = config ?: return
        if (web == null && issue == null) return loadHome()
        if (issue == Problem.OFFLINE && !offline()) return loadHome()
        if (offline() && (web != null || issue == Problem.SERVER)) return showProblem(Problem.OFFLINE)
        if (issue == Problem.OFFLINE) return
        if (saved.network == null && saved.remote == null) return
        // A failed page has no WebView. Still switch origins when leaving or returning home.
        val next = routes.resolve(saved)?.origin
        if (next != attemptedOrigin || issue == Problem.NETWORK && next != null) loadHome()
    }

    private fun offline() = getSystemService(ConnectivityManager::class.java).activeNetwork == null

    private fun loading(active: Boolean) {
        ui.root.removeCallbacks(slowLoad)
        if (active) {
            capture.invalidate()
            forgetSurface()
            ui.root.postDelayed(slowLoad, 9_000)
        }
        ui.loading.isVisible = active
        ui.root.removeCallbacks(timeout)
        if (active) ui.root.postDelayed(timeout, 30_000)
        if (active) recovery.stop() else web?.let(recovery::watch)
    }

    private fun showOffline(busy: Boolean) {
        val panel = offlinePanel ?: (ui.offlineStub.inflate() as OfflinePanel).also {
            offlinePanel = it
            it.retry = { if (showingOffline && web == null && !setup.active) loadHome() }
            it.settings = ::controls
        }
        capture.invalidate()
        panel.connecting(busy)
        ui.problemDetails.isVisible = false
        panel.isVisible = true
        ui.problem.isVisible = true
        ui.browser.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        ui.root.setBackgroundColor(getColor(R.color.night_canvas))
        barIcons(false)
        power.refresh()
    }

    private fun hideOffline() {
        if (!showingOffline) return
        offlinePanel?.isVisible = false
        ui.problem.isVisible = false
        ui.problemDetails.isVisible = true
        ui.browser.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
        ui.root.setBackgroundColor(getColor(R.color.canvas))
        barIcons(resources.getBoolean(R.bool.light_surface))
    }

    private fun barIcons(light: Boolean) {
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = light
            isAppearanceLightNavigationBars = light
        }
    }

    private fun showProblem(problem: Problem) {
        pendingAssist = null
        retryPortal = Product.kiosk && inKiosk && config?.dashboard?.path == "/" &&
            (problem == Problem.SERVER || problem == Problem.OFFLINE || problem == Problem.WEBVIEW) &&
            (retryPortal || selected?.let { PortalPower.onPortal(it, web?.url) } == true)
        disposeBrowser()
        issue = problem
        val choose = problem == Problem.NETWORK && config?.needsSecurityChoice == true
        val offerExternal = problem == Problem.NETWORK && config?.canEditServer == true
        ui.awayConnection.isVisible = offerExternal
        ui.problemTitle.setText(if (choose) R.string.connection_security else problem.title)
        ui.problemDetail.setText(when {
            offerExternal -> R.string.external_recovery
            choose -> R.string.upgrade_network_help
            else -> problem.detail
        })
        ui.retry.setText(if (choose) R.string.choose_security else R.string.retry)
        if (problem == Problem.OFFLINE || problem == Problem.SERVER) {
            val remaining = 1_600 - (SystemClock.elapsedRealtime() - startedAt)
            if (remaining > 0 && !showingOffline) ui.root.postDelayed(delayedOffline, remaining)
            else showOffline(false)
        } else {
            hideOffline()
            ui.problem.isVisible = true
            power.refresh()
        }
        recovery.error(problem)
    }

    private fun confirmExternal(link: Dashboard) {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.open_browser)
            .setMessage(getString(R.string.browser_message, link.origin))
            .setPositiveButton(R.string.continue_link) { _, _ ->
                if (!inKiosk) openExternal(link.url)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun androidSettingsAllowed(reply: (Boolean) -> Unit) {
        val page = web ?: return reply(false)
        val saved = config ?: return reply(false)
        val home = selected ?: return reply(false)
        // The unlocked settings dialog owns focus, not the WebView behind it.
        readAndroidSettingsAccess(page, home, current = {
            web === page && authenticatedPage === page && selected === home && config === saved &&
                device.showing && !protection.pin.showing && !screen.covered && !setup.active &&
                !isFinishing && !isDestroyed && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
                !ui.loading.isVisible && !showingOffline && issue == null && !offline() && page.isShown &&
                (!home.local || canReachLocalHomes()) && saved.permitsAppTap(home, routes.currentFor(saved.network))
        }, reply = reply)
    }

    internal fun controls() {
        if (config == null || setup.active || screen.covered || device.showing) return
        portalVoice.close()
        cameraTalk.close()
        surface?.stopMotion()
        if (!inKiosk) device.show()
        else protection.pin.authorize {
            if (inKiosk && !setup.active && !screen.covered &&
                lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) device.show()
        }
    }

    override fun onUserInteraction() {
        super.onUserInteraction()
        if (lockScreen) return
        if (::setup.isInitialized) setup.addressInteraction()
        capture.invalidate()
        surface?.stopMotion()
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (lockScreen) return super.dispatchTouchEvent(event)
        // Keep the whole pointer stream, including a second finger, out of the WebView.
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            wakeGesture = ::screen.isInitialized && screen.covered
        }
        if (wakeGesture) {
            if (event.actionMasked == MotionEvent.ACTION_UP) screen.wake()
            return true
        }
        if (inKiosk && ::screen.isInitialized && !screen.covered && protection.locked &&
            event.actionMasked == MotionEvent.ACTION_DOWN) {
            val corner = 28 * resources.displayMetrics.density
            if (event.x < corner && event.y < corner) {
                cornerTaps = if (event.eventTime - lastTap < 900) cornerTaps + 1 else 1
                lastTap = event.eventTime
                if (cornerTaps >= 5) { cornerTaps = 0; controls() }
                return true
            }
            cornerTaps = 0
        }
        return super.dispatchTouchEvent(event)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (lockScreen) return
        if (!hasFocus) {
            capture.invalidate()
            portalVoice.pause()
            cameraTalk.pause()
            surface?.stopMotion()
        }
        if (hasFocus && inKiosk) kiosk.hideBars()
        if (config?.remoteProtection == true && ::protection.isInitialized) client.refreshStatus()
        if (hasFocus && ::setup.isInitialized) {
            surface?.resume()
            offerDashboardOptions()
        }
    }

    private fun offerDashboardOptions() {
        if (pendingAssist != null) {
            openPendingAssist()
            return
        }
        if (web != null && !ui.loading.isVisible && !showingOffline && !setup.active && !device.showing &&
            !protection.pin.showing && !screen.covered && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            if (!draft.offerKioskHome(this, homeApp, surface?.dashboardVisible == true && hasWindowFocus()))
                config?.let(device::offerNotifications)
        }
        ui.root.post(power::refresh)
    }

    override fun onResume() {
        super.onResume()
        if (lockScreen) {
            appLock.onResume()
            return
        }
        device.apps.resume()
        if (restoreDashboard || notificationPage != null) loadHome()
        config?.let { LocationSharing.schedule(this, it) }
        checkRoute()
        setup.resume()
        web?.onResume()
        offerDashboardOptions()
        screen.resume()
        power.start()
        if (inKiosk) protection.resume()
    }

    override fun onPostResume() {
        super.onPostResume()
        if (lockScreen) return
        if (pendingSettings) {
            pendingSettings = false
            if (!inKiosk) controls()
        }
        // ComponentActivity may still report STARTED here, especially after
        // Android temporarily takes focus without stopping this activity.
        ui.root.post {
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                watchBrowser()
                surface?.resume()
                openPendingAssist()
            }
        }
    }

    private fun watchBrowser() {
        recovery.stop()
        RecoveryReceiver.watch(this, inKiosk)
        issue?.let(recovery::error) ?: web?.let(recovery::watch)
    }

    override fun onStart() {
        super.onStart()
        if (lockScreen) return
        if (appLock.onReturn()) {
            lockScreen = true
            if (!appLock.waitingForChange) recreate()
            return
        }
        getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(watcher)
        networkWatching = true
        startClient()
    }

    override fun onPause() {
        if (lockScreen) return super.onPause()
        // Keep this drawer only across its own Android permission prompt. Leaving
        // View, even during that prompt, still ends the PIN session in onStop.
        if (inKiosk && !device.requestingPermissions) device.close()
        power.stop()
        capture.invalidate()
        RecoveryReceiver.watch(this, false)
        recovery.stop()
        surface?.stop()
        screen.pause()
        portalVoice.pause()
        cameraTalk.pause()
        cameraChime.stop()
        assist.pause()
        web?.onPause()
        if (web != null) CookieManager.getInstance().flush()
        super.onPause()
    }

    override fun onStop() {
        if (lockScreen) return super.onStop()
        appLock.onStop()
        if (appLock.enabled) device.close()
        pendingAssist = null
        dismissLaunchBrand()
        if (inKiosk) closeKioskSettings()
        portalVoice.close()
        cameraTalk.close()
        assist.close()
        client.stop()
        // A paused WebView may retain active sockets. Recreate HTTP sessions only after
        // checking the foreground network again, including after the device sleeps.
        if (selected?.usesHttp == true) disposeBrowser()
        setup.background()
        if (networkWatching) getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(watcher)
        networkWatching = false
        super.onStop()
    }

    private fun forgetSurface() {
        portalVoice.close()
        cameraTalk.close()
        cameraChime.stop()
        authenticatedPage = null
        surface?.stop()
        surface = null
    }

    private fun disposeBrowser() {
        missingDashboard = null
        ui.root.portal = false
        ui.root.removeCallbacks(delayedOffline)
        capture.invalidate()
        forgetSurface()
        client.stop()
        assist.close()
        selected = null
        loading(false)
        recovery.stop()
        val previous = web ?: return
        web = null
        previous.stopLoading()
        ui.browser.removeView(previous)
        Handler(mainLooper).post { previous.destroy() }
    }

    override fun onDestroy() {
        appLock.onDestroy()
        if (!::ui.isInitialized) return super.onDestroy()
        store.stopObserving(registrationChanged)
        device.close()
        screen.close()
        draft.changed = null
        setup.release()
        disposeBrowser()
        super.onDestroy()
    }
}
