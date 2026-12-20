package com.smartqasa.view

import android.content.Intent
import android.net.ConnectivityManager
import android.os.Bundle
import android.os.Handler
import android.webkit.CookieManager
import android.webkit.WebView
import android.widget.Toast
import androidx.activity.SystemBarStyle
import androidx.activity.addCallback
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.core.view.isVisible
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.smartqasa.view.browser.DashboardClient
import com.smartqasa.view.browser.Problem
import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.databinding.ActivityMainBinding
import com.smartqasa.view.discovery.canReachLocalHomes
import com.smartqasa.view.kiosk.HomeApp
import com.smartqasa.view.kiosk.KioskController

class MainActivity : AppCompatActivity() {
    private lateinit var ui: ActivityMainBinding
    private lateinit var kiosk: KioskController
    private val store by lazy { SettingsStore(this) }
    private var config: Configuration? = null
    private var web: WebView? = null
    private val inKiosk get() = config?.display?.kiosk == true
    private val timeout = Runnable { showProblem(Problem.SERVER) }
    private val form = SetupForm(this, ::open)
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

        ui.home.setOnClickListener { loadHome() }
        ui.origin.setOnClickListener { loadHome() }
        ui.reload.setOnClickListener { web?.reload() ?: loadHome() }
        ui.help.setOnClickListener { signInHelp(inKiosk) }
        ui.settings.setOnClickListener { edit() }
        ui.retry.setOnClickListener { loadHome() }
        ui.options.setOnClickListener { if (inKiosk) controls() else edit() }

        onBackPressedDispatcher.addCallback(this) {
            val current = web
            when {
                editing -> config?.let { open(it) } ?: finish()
                inKiosk -> controls()
                current != null && current.canGoBack() -> current.goBack()
                else -> finish()
            }
        }

        form.pendingSearch = state?.getBoolean("search") ?: false
        config = store.read()
        homeApp.restore(state, inKiosk)
        if (!inKiosk && (config == null || state?.getBoolean("editing") == true)) edit()
        else open(requireNotNull(config))
        if (state == null) showLaunchBrand(splash)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        homeApp.save(outState)
        outState.putBoolean("editing", editing)
        outState.putBoolean("search", form.pendingSearch)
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
        editing = true
        disposeBrowser()
        form.show()
    }

    private fun open(saved: Configuration) {
        form.stop()
        editing = false
        fitScreen(ui.root)
        config = saved
        ui.toolbar.isVisible = !inKiosk
        ui.origin.text = saved.dashboard.origin
        ui.options.setText(if (inKiosk) R.string.controls else R.string.settings)
        kiosk.apply(saved.display)
        loadHome()
    }

    private fun loadHome() {
        val home = config?.dashboard ?: return
        disposeBrowser()
        ui.problem.isVisible = false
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
        ui.browser.addView(view)
        DashboardClient(
            home, inKiosk, ::offline,
            loading = { if (web === view) loading(it) },
            problem = { if (web === view) showProblem(it) },
            external = { if (web === view && !inKiosk) confirmExternal(it) },
            blocked = { Toast.makeText(this, R.string.blocked, Toast.LENGTH_SHORT).show() },
        ).attach(view)
        loading(true)
        view.loadUrl(home.url)
    }

    private fun offline() = getSystemService(ConnectivityManager::class.java).activeNetwork == null

    private fun loading(active: Boolean) {
        ui.loading.isVisible = active
        ui.root.removeCallbacks(timeout)
        if (active) ui.root.postDelayed(timeout, 30_000)
    }

    private fun showProblem(problem: Problem) {
        disposeBrowser()
        ui.problemTitle.setText(problem.title)
        ui.problemDetail.setText(problem.detail)
        ui.problem.isVisible = true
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
        val homeChoice = if (homeApp.isCurrent()) R.string.change_home else R.string.use_home
        val choices = arrayOf(R.string.dashboard_home, R.string.help, R.string.exit_kiosk, homeChoice)
        kioskDialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.controls)
            .setItems(choices.map { getString(it) }.toTypedArray()) { _, index ->
                when (choices[index]) {
                    R.string.dashboard_home -> loadHome()
                    R.string.help -> kioskDialog = signInHelp(kiosk = true)
                    R.string.exit_kiosk -> homeApp.requestExit()
                    homeChoice -> homeApp.choose()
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

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && inKiosk) kiosk.hideBars()
    }

    override fun onResume() {
        super.onResume()
        web?.onResume()
    }

    override fun onPause() {
        web?.onPause()
        if (web != null) CookieManager.getInstance().flush()
        super.onPause()
    }

    override fun onStop() {
        form.stop()
        super.onStop()
    }

    private fun disposeBrowser() {
        loading(false)
        val previous = web ?: return
        web = null
        ui.browser.removeView(previous)
        Handler(mainLooper).post { previous.destroy() }
    }

    override fun onDestroy() {
        disposeBrowser()
        super.onDestroy()
    }
}
