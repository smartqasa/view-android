package com.smartqasa.view

import android.content.Intent
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Bundle
import android.os.Handler
import android.view.MotionEvent
import android.webkit.CookieManager
import android.webkit.WebView
import android.widget.Toast
import androidx.activity.SystemBarStyle
import androidx.activity.addCallback
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.Lifecycle
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.smartqasa.view.browser.DashboardClient
import com.smartqasa.view.browser.Problem
import com.smartqasa.view.browser.BrowserRecovery
import com.smartqasa.view.connection.FrontendAuth
import com.smartqasa.view.connection.Onboarding
import com.smartqasa.view.connection.SetupState
import com.smartqasa.view.connection.Session
import com.smartqasa.view.assist.Assist
import com.smartqasa.view.mobile.AlertOptions
import com.smartqasa.view.mobile.LocationSharing
import com.smartqasa.view.mobile.AlertService
import com.smartqasa.view.mobile.Command
import com.smartqasa.view.mobile.Outcome
import com.smartqasa.view.mobile.Request
import com.smartqasa.view.mobile.MobileApp
import com.smartqasa.view.mobile.ManagedDevice
import com.smartqasa.view.connection.HomeRoutes
import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.databinding.ActivityMainBinding
import com.smartqasa.view.discovery.canReachLocalHomes
import com.smartqasa.view.kiosk.HomeApp
import com.smartqasa.view.kiosk.KioskController
import com.smartqasa.view.kiosk.KioskScreen
import com.smartqasa.view.kiosk.Controls
import com.smartqasa.view.kiosk.Protection
import com.smartqasa.view.kiosk.RecoveryReceiver
import com.smartqasa.view.kiosk.note
import com.smartqasa.view.updates.Trigger
import com.smartqasa.view.updates.UpdateLog
import com.smartqasa.view.updates.Updates
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {
    private lateinit var ui: ActivityMainBinding
    private lateinit var kiosk: KioskController
    private lateinit var screen: KioskScreen
    private lateinit var protection: Protection
    private lateinit var device: Controls
    private var cornerTaps = 0
    private var lastTap = 0L
    private val recovery = BrowserRecovery(
        active = { inKiosk && protection.recovery && !setup.active && !editing &&
            lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) },
        retry = ::loadHome, failed = { showProblem(Problem.WEBVIEW) },
    )
    private val store by lazy { SettingsStore(this) }
    private var config: Configuration? = null
    private var web: WebView? = null
    private val inKiosk get() = config?.display?.kiosk == true
    private val timeout = Runnable { showProblem(Problem.SERVER) }
    private val form = SetupForm(this)
    private val draft by viewModels<SetupState>()
    private lateinit var setup: Onboarding
    private var issue: Problem? = null
    private var selected: Dashboard? = null
    private var attemptedOrigin: String? = null
    private val assist = Assist(this)
    private val routes by lazy { HomeRoutes(this, lifecycle) }
    private val mobile by lazy { MobileApp(this, routes, ::maintenance) { screen.state } }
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
    private val homeApp = HomeApp(this, ::exitToPhone)
    private var kioskDialog: AlertDialog? = null
    private var editing = false

    override fun onCreate(state: Bundle?) {
        val splash = installSplashScreen()
        super.onCreate(state)
        val canvas = getColor(R.color.canvas)
        val bars = if (resources.getBoolean(R.bool.light_surface)) {
            SystemBarStyle.light(canvas, getColor(R.color.night_canvas))
        } else SystemBarStyle.dark(canvas)
        enableEdgeToEdge(statusBarStyle = bars, navigationBarStyle = bars)
        ui = ActivityMainBinding.inflate(layoutInflater)
        kiosk = KioskController(window)
        screen = KioskScreen(this, kiosk)
        protection = Protection(this, ::watchBrowser)
        device = Controls(this, screen, { config }, ::updateControls, { protection.locked }, protection::show,
            ::maintenanceSettings, protection::chooseRecovery) {
            disposeBrowser()
            setup.start(config, locationOnly = true)
        }

        ui.home.setOnClickListener { loadHome() }
        ui.origin.setOnClickListener { loadHome() }
        ui.reload.setOnClickListener { web?.reload() ?: loadHome() }
        ui.help.setOnClickListener { signInHelp(inKiosk) }
        ui.settings.setOnClickListener { edit() }
        ui.assist.setOnClickListener { openHomeAssist(null) }
        ui.retry.setOnClickListener {
            when {
                issue == Problem.NETWORK && config?.needsSecurityChoice == true -> {
                    fun choose() = setup.start(config, networkOnly = true)
                    if (inKiosk) protection.pin.authorize(::choose) else choose()
                }
                issue != Problem.SESSION -> loadHome()
                inKiosk -> protection.pin.authorize(::reauthenticate)
                else -> reauthenticate()
            }
        }
        ui.options.setOnClickListener { if (inKiosk) controls() else edit() }

        onBackPressedDispatcher.addCallback(this) {
            val current = web
            when {
                screen.covered -> screen.wake()
                setup.active -> setup.back()
                editing -> config?.let { open(it) } ?: finish()
                inKiosk -> controls()
                current != null && current.canGoBack() -> current.goBack()
                else -> finish()
            }
        }

        config = store.read()
        UpdateLog(this).reconcile(System.currentTimeMillis())
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                while (isActive) {
                    config?.takeIf { (it.overnight || it.remoteUpdates) && !editing && !setup.active }?.let {
                        Updates.request(this@MainActivity, it, Trigger.PERIODIC)
                    }
                    delay(900_000L)
                }
            }
        }
        homeApp.restore(state, inKiosk)
        setup = Onboarding(this, draft, routes, cancel = {
            if (config == null) finish() else if (editing) edit() else open(checkNotNull(config))
        }, complete = ::saveAndOpen)
        draft.changed = setup::render
        editing = state?.getBoolean("editing") == true && config != null && !inKiosk
        when {
            setup.active -> setup.render()
            config == null -> setup.start()
            editing -> edit()
            else -> open(requireNotNull(config))
        }
        if (state == null) showLaunchBrand(splash)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        homeApp.save(outState)
        outState.putBoolean("editing", editing)
        super.onSaveInstanceState(outState)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (inKiosk && homeApp.offered && intent.action == Intent.ACTION_MAIN &&
            intent.hasCategory(Intent.CATEGORY_HOME)) {
            kioskDialog?.dismiss()
            loadHome()
        }
    }

    private fun edit() {
        if (inKiosk) return
        val saved = config ?: return
        editing = true
        disposeBrowser()
        form.show(saved, { setup.start(config) }, { setup.start(config, networkOnly = true) },
            ::maintenanceSettings, device::show, ::saveAndOpen)
    }

    private fun saveAndOpen(saved: Configuration) {
        store.save(saved)
        open(saved)
    }

    private fun reauthenticate() {
        val saved = config ?: return
        if (routes.resolve(saved) == null) return showProblem(Problem.NETWORK)
        disposeBrowser()
        setup.start(saved, signInAgain = true)
    }

    private fun open(saved: Configuration) {
        setup.release()
        editing = false
        fitScreen(ui.root)
        config = saved
        LocationSharing.schedule(this, saved)
        Updates.schedule(this, saved)
        if (!AlertOptions(this).any(saved)) AlertService.sync(this, saved)
        ui.toolbar.isVisible = !inKiosk
        ui.origin.text = saved.dashboard.origin
        ui.options.setText(if (inKiosk) R.string.controls else R.string.settings)
        screen.configure(saved.display)
        RecoveryReceiver.watch(this, inKiosk && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
        if (inKiosk && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) protection.resume()
        loadHome()
    }

    private fun loadHome() {
        val saved = config ?: return
        disposeBrowser()
        issue = null
        ui.problem.isVisible = false
        val home = routes.resolve(saved)
        attemptedOrigin = home?.origin
        if (home == null) {
            if (saved.needsSecurityChoice && !canReachLocalHomes()) return showProblem(Problem.PERMISSION)
            return showProblem(Problem.NETWORK)
        }
        selected = home
        ui.origin.text = home.origin
        if (home.local && !canReachLocalHomes()) return showProblem(Problem.PERMISSION)
        if (offline()) return showProblem(Problem.OFFLINE)
        val view = try {
            WebView(this)
        } catch (_: RuntimeException) {
            return showProblem(Problem.WEBVIEW)
        }
        // DayNight supplies the system color scheme to WebView. Leave dashboard CSS in charge.
        view.setBackgroundColor(getColor(R.color.canvas))
        web = view
        ui.assist.isVisible = true
        ui.browser.addView(view)
        DashboardClient(
            home, inKiosk, ::offline,
            loading = { started ->
                if (web === view) {
                    if (started) ui.assist.isVisible = true
                    loading(started)
                    if (!started && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                        config?.let(device::offerNotifications)
                    }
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
            permitted = { routes.resolve(saved)?.origin == home.origin },
        ).attach(view)
        if (saved.credential != null) {
            if (saved.credential.isEmpty()) return showProblem(Problem.SESSION)
            FrontendAuth.install(view, lifecycleScope, saved, home, routes,
                current = { web === view && routes.resolve(saved)?.origin == home.origin },
                problem = ::showProblem,
                showAssist = ::openHomeAssist,
                assistDock = { present -> ui.assist.isVisible = !present },
                signedOut = {
                    val ended = (config ?: saved).copy(credential = "")
                    config = ended
                    store.save(ended)
                    LocationSharing.schedule(this, ended)
                    AlertService.sync(this, ended)
                    showProblem(Problem.SESSION)
                },
            )
            if (web !== view) return
        }
        loading(true)
        view.loadUrl(if (saved.credential == null) home.url else home.forFrontend())
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) startMobile()
    }

    private fun openHomeAssist(pipeline: String?) {
        if (!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) || !hasWindowFocus()) return
        val saved = config ?: return
        val site = selected ?: return
        if (screen.covered || web == null || routes.resolve(saved)?.origin != site.origin) return
        if (saved.credential.isNullOrEmpty()) {
            Toast.makeText(this, R.string.reconnect, Toast.LENGTH_LONG).show()
        } else assist.show(Session(routes, saved, site), pipeline)
    }

    private fun startMobile() {
        val saved = config ?: return
        val site = selected ?: return
        if (web != null && !editing && !setup.active) mobile.start(Session(routes, saved, site))
    }

    private fun maintenanceSettings() {
        val saved = config ?: return
        mobile.settings(saved) { enabled ->
            val updated = saved.copy(commands = enabled)
            config = updated
            store.save(updated)
            startMobile()
        }
    }

    private fun updateControls(updated: Configuration) {
        val previous = config ?: return
        config = updated
        store.save(updated)
        if (previous.display != updated.display) screen.configure(updated.display)
        if (previous.overnight != updated.overnight) Updates.schedule(this, updated)
        if (previous.beta != updated.beta || !previous.remoteUpdates && updated.remoteUpdates ||
            !previous.overnight && updated.overnight) Updates.request(this, updated, Trigger.CHECK)
        if (previous.remoteAudio != updated.remoteAudio || previous.remoteDisplay != updated.remoteDisplay ||
            previous.remoteUpdates != updated.remoteUpdates)
            startMobile()
    }

    private fun maintenance(request: Request, source: Dashboard): Outcome {
        val current = web ?: return Outcome.BUSY
        val saved = config ?: return Outcome.DENIED
        val network = routes.currentFor(saved.network)
        if (!request.allowed(saved) || source.usesHttp ||
            saved.controlRoute(network)?.origin != source.origin ||
            saved.route(network)?.origin != selected?.origin) return Outcome.DENIED
        return when (request.command) {
            Command.RESTART -> {
                if (protection.locked) return Outcome.UNSUPPORTED
                startActivity(Intent.makeRestartActivityTask(componentName))
                Outcome.REQUESTED
            }
            Command.CLEAR_CACHE -> {
                current.clearCache(true)
                current.reload()
                Outcome.CLEARED
            }
            Command.REBOOT -> ManagedDevice(this).requestReboot()
            Command.CHECK_UPDATE, Command.UPDATE_VIEW -> Updates.request(this, saved,
                if (request.command == Command.CHECK_UPDATE) Trigger.CHECK else Trigger.INSTALL, remote = true)
            Command.CHANNEL_STABLE, Command.CHANNEL_BETA, Command.OVERNIGHT_ON, Command.OVERNIGHT_OFF -> {
                if (!Updates.supported(this, saved)) return Outcome.UNSUPPORTED
                val updated = when (request.command) {
                    Command.CHANNEL_STABLE, Command.CHANNEL_BETA ->
                        saved.copy(beta = request.command == Command.CHANNEL_BETA)
                    else -> saved.copy(overnight = request.command == Command.OVERNIGHT_ON)
                }
                updateControls(updated)
                Outcome.APPLIED
            }
            Command.SCREEN_ON -> { screen.wake(); Outcome.APPLIED }
            Command.SCREEN_OFF, Command.SCREENSAVER -> {
                screen.show(request.command == Command.SCREEN_OFF)
                if (screen.covered) Outcome.APPLIED else Outcome.BUSY
            }
            Command.BRIGHTNESS -> device.setBrightness(request.value ?: return Outcome.DENIED)
            Command.KEEP_AWAKE -> {
                updateControls(saved.copy(display = saved.display.copy(keepAwake = request.value == 1)))
                Outcome.APPLIED
            }
            Command.SAVER_MINUTES -> {
                screen.prefs.edit().putInt("minutes", request.value ?: return Outcome.DENIED).apply()
                screen.reset()
                Outcome.APPLIED
            }
            Command.BROWSER_RECOVERY -> {
                screen.prefs.edit().putBoolean("recovery", request.value == 1).apply()
                watchBrowser()
                Outcome.APPLIED
            }
            Command.VOLUME -> device.levels.apply(request.channel ?: return Outcome.DENIED,
                request.value ?: return Outcome.DENIED, request.steps)
        }
    }

    private fun checkRoute() {
        if (setup.active) return setup.checkRoute()
        val saved = config ?: return
        if (editing) return
        if (web == null && issue == null) return loadHome()
        if (issue == Problem.OFFLINE && !offline()) return loadHome()
        if (saved.network == null && saved.remote == null) return
        // A failed page has no WebView. Still switch origins when leaving or returning home.
        val next = routes.resolve(saved)?.origin
        if (next != attemptedOrigin || issue == Problem.NETWORK && next != null) loadHome()
    }

    private fun offline() = getSystemService(ConnectivityManager::class.java).activeNetwork == null

    private fun loading(active: Boolean) {
        ui.loading.isVisible = active
        ui.root.removeCallbacks(timeout)
        if (active) ui.root.postDelayed(timeout, 30_000)
        if (active) recovery.stop() else web?.let(recovery::watch)
    }

    private fun showProblem(problem: Problem) {
        disposeBrowser()
        issue = problem
        val choose = problem == Problem.NETWORK && config?.needsSecurityChoice == true
        ui.problemTitle.setText(if (choose) R.string.connection_security else problem.title)
        ui.problemDetail.setText(if (choose) R.string.upgrade_network_help else problem.detail)
        ui.retry.setText(if (choose) R.string.choose_security else R.string.retry)
        ui.problem.isVisible = true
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

    private fun controls() {
        if (!inKiosk) return
        protection.pin.authorize { if (inKiosk) openControls() }
    }

    private fun openControls() {
        val homeChoice = if (homeApp.isCurrent()) R.string.change_home else R.string.use_home
        val saved = config ?: return
        val choices = buildList {
            addAll(listOf(R.string.dashboard_home, R.string.help, R.string.exit_kiosk, homeChoice))
            if (saved.canEditConnection) add(R.string.connection_security)
            addAll(listOf(R.string.maintenance, R.string.device_controls, R.string.safety, R.string.privacy_policy))
        }
        kioskDialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.controls)
            .setItems(choices.map { getString(it) }.toTypedArray()) { _, index ->
                when (choices[index]) {
                    R.string.dashboard_home -> loadHome()
                    R.string.help -> kioskDialog = signInHelp(kiosk = true)
                    R.string.exit_kiosk -> if (protection.locked) note(R.string.stop_first) else homeApp.requestExit()
                    homeChoice -> if (protection.locked) note(R.string.stop_first) else homeApp.choose()
                    R.string.connection_security -> {
                        disposeBrowser()
                        setup.start(saved, networkOnly = true)
                    }
                    R.string.maintenance -> maintenanceSettings()
                    R.string.device_controls -> device.show()
                    R.string.safety -> protection.show()
                    R.string.privacy_policy -> kioskDialog = showPrivacyPolicy()
                }
            }
            .setNegativeButton(R.string.close, null)
            .show()
    }

    private fun exitToPhone() {
        val current = config ?: return
        val phone = current.copy(display = current.display.copy(kiosk = false))
        store.save(phone)
        open(phone)
    }

    override fun onUserInteraction() {
        super.onUserInteraction()
        if (::screen.isInitialized && inKiosk) screen.reset()
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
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
        if (hasFocus && inKiosk) kiosk.hideBars()
        if (hasFocus && ::screen.isInitialized) screen.reset()
    }

    override fun onResume() {
        super.onResume()
        config?.let { LocationSharing.schedule(this, it) }
        checkRoute()
        setup.resume()
        web?.onResume()
        if (web != null && !ui.loading.isVisible && !setup.active && !editing) config?.let(device::offerNotifications)
        screen.resume()
        if (inKiosk) protection.resume()
    }

    override fun onPostResume() {
        super.onPostResume()
        watchBrowser()
    }

    private fun watchBrowser() {
        recovery.stop()
        RecoveryReceiver.watch(this, inKiosk)
        issue?.let(recovery::error) ?: web?.let(recovery::watch)
    }

    override fun onStart() {
        super.onStart()
        getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(watcher)
        startMobile()
    }

    override fun onPause() {
        RecoveryReceiver.watch(this, false)
        recovery.stop()
        screen.pause()
        assist.pause()
        web?.onPause()
        if (web != null) CookieManager.getInstance().flush()
        super.onPause()
    }

    override fun onStop() {
        if (inKiosk) { device.close(); kioskDialog?.dismiss() }
        assist.close()
        mobile.stop()
        // A paused WebView may retain active sockets. Recreate HTTP sessions only after
        // checking the foreground network again, including after the device sleeps.
        if (selected?.usesHttp == true) disposeBrowser()
        setup.background()
        getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(watcher)
        super.onStop()
    }

    private fun disposeBrowser() {
        mobile.stop()
        assist.close()
        ui.assist.isVisible = false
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
        device.close()
        screen.close()
        draft.changed = null
        setup.release()
        disposeBrowser()
        super.onDestroy()
    }
}
