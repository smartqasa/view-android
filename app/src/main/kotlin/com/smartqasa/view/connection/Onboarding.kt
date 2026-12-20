package com.smartqasa.view.connection

import android.Manifest
import android.net.ConnectivityManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.View
import android.webkit.WebView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.smartqasa.view.Configuration
import com.smartqasa.view.R
import com.smartqasa.view.SettingsStore
import com.smartqasa.view.browser.DashboardClient
import com.smartqasa.view.browser.Problem
import com.smartqasa.view.confirmKiosk
import com.smartqasa.view.core.Authorization
import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.core.DisplayMode
import com.smartqasa.view.core.HomeNetwork
import com.smartqasa.view.core.NearbyHome
import com.smartqasa.view.databinding.SignInBinding
import com.smartqasa.view.discovery.HomeSearch
import com.smartqasa.view.discovery.canReachLocalHomes
import com.smartqasa.view.fitScreen
import com.smartqasa.view.showPrivacyPolicy
import com.smartqasa.view.signInHelp

internal class Onboarding(
    private val activity: AppCompatActivity,
    private val draft: SetupState,
    private val routes: HomeRoutes,
    private val cancel: () -> Unit,
    private val complete: (Configuration) -> Unit,
) {
    private val store = SettingsStore(activity.applicationContext)
    private val main = Handler(Looper.getMainLooper())
    private var search: HomeSearch? = null
    private var login: WebView? = null
    private val kiosk get() = draft.mode?.kiosk == true
    private val offline get() = activity.getSystemService(ConnectivityManager::class.java).activeNetwork == null
    private val denied = activity.registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        when (draft.step) {
            Step.SEARCH -> if (granted) discover() else manualAfterDenial()
            Step.MANUAL -> if (granted) submit() else manualAfterDenial()
            else -> Unit
        }
    }
    private val location = activity.registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (draft.step == Step.NETWORK) {
            draft.networkWarning = routes.forSetup()?.startsWith(HomeNetwork.WIFI) != true
            render()
        }
    }

    private fun text(id: Int) = activity.getString(id)
    private fun page(id: Int) = Page(activity, id)
    private fun Page.help() = link(R.id.help, R.string.help) { activity.signInHelp(kiosk) }
    private fun Page.privacy() = link(R.id.privacyPolicy, R.string.privacy_policy) { activity.showPrivacyPolicy() }
    private fun go(next: Step) = draft.go(next)
    val active get() = draft.step != null

    fun start(saved: Configuration? = null, networkOnly: Boolean = false, signInAgain: Boolean = false) {
        draft.start(saved, networkOnly, signInAgain)
    }

    fun render() {
        release()
        when (draft.step) {
            Step.MODE -> modes()
            Step.WELCOME -> welcome()
            Step.SEARCH -> if (activity.canReachLocalHomes()) discover() else {
                page(R.string.search_title).progress()
                denied.launch(Manifest.permission.ACCESS_LOCAL_NETWORK)
            }
            Step.MANUAL -> manual()
            Step.LOGIN -> signIn()
            Step.CHECKING -> page(R.string.checking).progress()
            Step.ERROR -> failure()
            Step.NAME -> nameDevice()
            Step.UNAVAILABLE -> page(R.string.no_mobile).apply {
                copy(text(R.string.no_mobile_help))
                action(R.id.retry, R.string.retry, true) { go(Step.LOGIN) }
                link(R.id.back, R.string.go_back) { back() }
            }
            Step.LOCAL -> page(R.string.local_title).apply {
                copy(text(R.string.local_info))
                action(R.id.next, R.string.next, true) { afterLocal() }
            }
            Step.LINK -> linkChoice()
            Step.SECURITY -> security()
            Step.NETWORK -> network()
            Step.DONE -> {
                val result = checkNotNull(draft.result)
                draft.clear()
                complete(result)
            }
            null -> Unit
        }
    }

    private fun modes() = page(R.string.pick_mode).apply {
        choice(R.id.phone, R.drawable.ic_phone, R.string.phone, R.string.phone_summary, draft.mode?.kiosk == false) {
            draft.mode = DisplayMode()
            go(Step.WELCOME)
        }
        choice(R.id.kiosk, R.drawable.ic_display, R.string.kiosk, R.string.kiosk_summary, kiosk) {
            activity.confirmKiosk {
                draft.mode = DisplayMode(kiosk = true)
                go(Step.WELCOME)
            }
        }
        privacy()
    }

    private fun welcome() = page(R.string.welcome).apply {
        copy(text(R.string.welcome_info))
        action(R.id.search, R.string.connect_server, true) {
            draft.denied = false
            draft.directEntry = false
            go(Step.SEARCH)
        }
        action(R.id.manual, R.string.manual) {
            draft.directEntry = true
            draft.denied = false
            go(Step.MANUAL)
        }
        link(R.id.learn, R.string.learn_more) {
            MaterialAlertDialogBuilder(activity).setTitle(R.string.intro)
                .setMessage(R.string.learn_detail).setPositiveButton(R.string.close, null).show()
        }
        help()
        privacy()
    }

    private fun discover() {
        val page = page(R.string.search_title)
        val status = page.copy(text(R.string.searching)).apply {
            id = R.id.searchStatus
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        val spinner = page.progress()
        val list = page.results()
        val again = page.action(R.id.retrySearch, R.string.find_again) { render() }.apply { isVisible = false }
        page.action(R.id.manual, R.string.manual) { go(Step.MANUAL) }
        page.help()
        fun update(homes: List<NearbyHome>, finished: Boolean, failed: Boolean) {
            list.removeAllViews()
            spinner.isVisible = homes.isEmpty() && !finished
            again.isVisible = finished && homes.isEmpty()
            status.setTextColor(activity.getColor(if (failed) R.color.error else R.color.secondary_text))
            page.heading(when {
                homes.size > 1 -> R.string.several_homes
                homes.size == 1 -> R.string.one_home
                finished -> R.string.none_found
                else -> R.string.search_title
            })
            status.setText(when {
                homes.isNotEmpty() -> R.string.choose_home
                failed -> R.string.discovery_failed
                finished -> R.string.no_homes
                else -> R.string.searching
            })
            homes.forEach { home ->
                val label = activity.getString(R.string.home_result, home.name, home.address)
                page.button(View.generateViewId(), label, homes.size == 1, list) {
                    val site = Dashboard.forSetup(home.address) ?: return@button
                    connect(site, manual = false)
                }
            }
        }
        var homes = emptyList<NearbyHome>()
        search = HomeSearch(activity, { found ->
            homes = found
            update(homes, false, false)
        }) { failed -> update(homes, true, failed) }.also { it.start() }
    }

    private fun manualAfterDenial() {
        draft.denied = true
        go(Step.MANUAL)
    }

    private fun manual() = page(R.string.manual_title).apply {
        if (draft.denied) copy(text(R.string.permission_help), R.color.warning)
        copy(text(R.string.manual_info))
        val input = input(R.id.address, R.string.address, draft.manual, true) { draft.manual = it }
        action(R.id.open, R.string.connect, true) {
            if (Dashboard.forSetup(draft.manual) == null) {
                input.error = text(R.string.address_error)
                input.editText?.requestFocus()
            } else submit()
        }
        help()
    }

    private fun submit() {
        val home = Dashboard.forSetup(draft.manual) ?: return
        if (home.local && Build.VERSION.SDK_INT >= 37 && !activity.canReachLocalHomes()) {
            denied.launch(Manifest.permission.ACCESS_LOCAL_NETWORK)
        } else connect(home, manual = true)
    }

    private fun connect(home: Dashboard, manual: Boolean) {
        fun proceed() {
            draft.fromManual = manual
            if (draft.site?.origin != home.origin) {
                val saved = draft.saved
                draft.reports = if (saved?.webhook != null &&
                    (saved.dashboard.origin == home.origin || saved.remote == home.origin)) saved.reports else true
            }
            draft.webhook = null
            draft.site = home
            draft.remote = null
            draft.auto = false
            go(Step.LOGIN)
        }
        if (manual && !home.usesHttp) return proceed()
        val warning = if (home.usesHttp) R.string.http_warning else R.string.known_home
        MaterialAlertDialogBuilder(activity)
            .setTitle(if (home.usesHttp) R.string.http_title else R.string.verify_server)
            .setMessage(activity.getString(warning, home.origin))
            .setPositiveButton(if (home.usesHttp) R.string.http_accept else R.string.connect) { _, _ -> proceed() }
            .setNegativeButton(R.string.go_back, null)
            .show()
    }

    private fun signIn() {
        val home = if (draft.reauth) {
            routes.resolve(draft.saved) ?: return draft.fail(Problem.NETWORK)
        } else checkNotNull(draft.site)
        if (offline) return draft.fail(Problem.OFFLINE)
        if (home.local && !activity.canReachLocalHomes()) return draft.fail(Problem.PERMISSION)
        val request = Authorization(home)
        val ui = SignInBinding.inflate(activity.layoutInflater)
        activity.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        ui.server.text = home.origin
        ui.back.setOnClickListener { back() }
        ui.signInHelp.setOnClickListener { activity.signInHelp(kiosk) }
        activity.fitScreen(ui.root)
        val web = try { WebView(activity) } catch (_: RuntimeException) { return draft.fail(Problem.WEBVIEW) }
        login = web
        web.isSaveEnabled = false
        web.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        web.setBackgroundColor(activity.getColor(R.color.canvas))
        ui.login.addView(web)
        val timeout = Runnable { if (login === web) draft.fail(Problem.SERVER) }
        fun loading(busy: Boolean) {
            if (login !== web) return
            ui.busy.isVisible = busy
            main.removeCallbacks(timeout)
            if (busy) main.postDelayed(timeout, 30_000)
        }
        DashboardClient(home, true, { offline }, ::loading,
            problem = { if (login === web) draft.fail(it) },
            external = {}, blocked = { if (login === web) draft.fail(Problem.REDIRECT) },
            returned = { url ->
                if (login === web) {
                    val code = request.consume(url)
                    when {
                        code == null -> draft.fail(Problem.SESSION)
                        draft.reauth && routes.resolve(draft.saved)?.origin != home.origin ->
                            draft.fail(Problem.NETWORK)
                        else -> authorize(home, code)
                    }
                }
            },
            permitted = { !draft.reauth || routes.resolve(draft.saved)?.origin == home.origin },
        ).attach(web)
        loading(true)
        web.loadUrl(request.url)
    }

    private fun authorize(site: Dashboard, code: String) {
        draft.run(Step.LOGIN, { HomeAssistant(site).authorize(code) }) { grant ->
            draft.grant = grant
            draft.authOrigin = site.origin
            if (draft.legacySignIn) finish(draft.saved?.network, draft.saved?.remote)
            else if (grant.canRegister) draft.go(Step.NAME)
            else draft.go(Step.UNAVAILABLE)
        }
    }

    private fun failure() = page(draft.failure.title).apply {
        copy(text(draft.failure.detail), R.color.error)
        draft.site?.let { copy(it.origin) }
        action(R.id.retry, R.string.retry, true) { go(draft.retry) }
        if (!draft.reauth && !draft.networkEdit) action(R.id.manual, R.string.manual) {
            draft.grant = null
            draft.manual = draft.site?.url.orEmpty()
            go(Step.MANUAL)
        }
        help()
    }

    private fun nameDevice() = page(R.string.device_title).apply {
        copy(text(R.string.device_info))
        val input = input(R.id.name, R.string.device_label, draft.name, false) { draft.name = it }
        val reporting = checkReports(draft.reports)
        copy(text(R.string.report_detail))
        fun registerLabel() = if (draft.reports) R.string.register_with_status else R.string.register_device
        val register = action(R.id.next, registerLabel(), true) {
            val name = draft.name.trim()
            if (name.isBlank()) {
                input.error = text(R.string.device_label)
                return@action
            }
            val grant = checkNotNull(draft.grant)
            val original = checkNotNull(draft.site)
            val selected = if (draft.reauth) routes.resolve(draft.saved) else original
            if (selected == null || selected.origin != draft.authOrigin) {
                draft.fail(Problem.NETWORK)
                return@action
            }
            val api = HomeAssistant(selected)
            val id = store.installationId(original.origin)
            draft.run(Step.NAME, { api.register(grant, name, id) }, ::afterRegistration)
        }
        reporting.setOnCheckedChangeListener { _, checked ->
            draft.reports = checked
            register.setText(registerLabel())
        }
        privacy()
    }

    private fun afterRegistration(registration: Registration) {
        val site = checkNotNull(draft.site)
        draft.webhook = registration.webhook
        if (draft.reauth) {
            finish(draft.saved?.network, draft.saved?.remote)
            return
        }
        draft.remote = registration.remote?.takeIf { it != site.origin }
        when {
            draft.remote != null -> draft.go(Step.LINK)
            site.local -> draft.go(Step.LOCAL)
            else -> afterLocal()
        }
    }

    private fun afterLocal() {
        if (draft.site?.usesHttp == true) draft.go(Step.SECURITY)
        else finish(null, null)
    }

    private fun linkChoice() = page(R.string.link_title).apply {
        copy(activity.getString(R.string.link_info, draft.remote))
        action(R.id.alwaysLink, R.string.use_link, true) { finish(null, draft.remote) }
        action(R.id.linkChoice, R.string.auto_link) {
            draft.auto = true
            pickNetwork(Step.LINK)
        }
        link(R.id.onlyHome, R.string.only_local) {
            draft.auto = false
            afterLocal()
        }
    }

    private fun security() = page(R.string.secure_title).apply {
        copy(text(R.string.secure_info))
        action(R.id.trusted, R.string.trusted, true) { pickNetwork(Step.SECURITY) }
        action(R.id.lessSecure, R.string.less_secure) {
            MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.less_secure)
                .setMessage(R.string.less_detail)
                .setPositiveButton(R.string.allow_any) { _, _ -> finish(HomeNetwork.ANY, null) }
                .setNegativeButton(R.string.go_back, null)
                .show()
        }
    }

    private fun pickNetwork(back: Step) {
        draft.networkWarning = false
        draft.networkBack = back
        go(Step.NETWORK)
    }

    private fun network() = page(R.string.network_title).apply {
        copy(text(R.string.network_detail))
        val current = routes.forSetup()
        if (draft.networkWarning) copy(text(R.string.ssid_missing), R.color.warning)
        fun trust(id: String) = finish(id, draft.remote.takeIf { draft.auto })
        if (current?.startsWith(HomeNetwork.WIFI) == true) {
            button(R.id.homeWifi, activity.getString(R.string.trust_wifi, current.removePrefix(HomeNetwork.WIFI)), true) {
                if (routes.forSetup() == current) trust(current) else render()
            }
        } else {
            action(R.id.homeWifi, R.string.ssid_permission, true) {
                location.launch(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION))
            }
        }
        action(R.id.homeEthernet, R.string.trust_ethernet) { trust(HomeNetwork.ETHERNET) }
        action(R.id.homeVpn, R.string.trust_vpn) { trust(HomeNetwork.VPN) }
    }

    private fun finish(policy: String?, remote: String?) {
        val saved = draft.saved
        val home = checkNotNull(draft.site)
        val mode = checkNotNull(draft.mode)
        val grant = draft.grant
        val edit = draft.networkEdit
        val registration = draft.webhook
        if (!edit && !draft.legacySignIn && registration.isNullOrBlank()) {
            draft.fail(Problem.REGISTRATION, Step.LOGIN)
            return
        }
        val reports = if (edit) saved?.reports == true else draft.reports
        draft.run(if (edit) Step.SECURITY else Step.LOGIN, {
            val secret = when {
                grant != null -> grant.refresh
                edit && saved?.credential == "" -> throw ConnectionFailure(Problem.SESSION)
                edit && !saved?.credential.isNullOrBlank() ->
                    Vault.open(saved.credential, saved.dashboard.origin, saved.remote)
                else -> {
                    check(edit)
                    null
                }
            }
            val credential = secret?.let { Vault.seal(it, home.origin, remote) }
            val hook = registration ?: saved?.webhook?.takeIf { edit }?.let {
                Vault.open(it, "hook:" + saved.dashboard.origin, saved.remote)
            }
            val sealedHook = hook?.let { Vault.seal(it, "hook:" + home.origin, remote) }
            Configuration(home, mode, credential, policy, remote, sealedHook,
                hook != null && reports, edit && saved?.commands == true,
                edit && saved?.remoteDisplay == true, edit && saved?.remoteAudio == true,
                edit && saved?.remoteUpdates == true, saved?.beta == true, saved?.overnight == true)
        }) {
            draft.result = it
            draft.go(Step.DONE)
        }
    }

    fun back() {
        fun exit() {
            draft.clear()
            cancel()
        }
        fun previousServer() {
            draft.grant = null
            if (draft.reauth || draft.networkEdit) exit()
            else go(if (draft.fromManual) Step.MANUAL else Step.SEARCH)
        }
        when (draft.step) {
            Step.MODE -> exit()
            Step.WELCOME -> if (draft.saved == null) go(Step.MODE) else exit()
            Step.SEARCH -> go(Step.WELCOME)
            Step.MANUAL -> go(if (draft.directEntry || draft.denied) Step.WELCOME else Step.SEARCH)
            Step.LOGIN, Step.NAME, Step.UNAVAILABLE, Step.ERROR, Step.CHECKING, Step.LINK, Step.LOCAL -> previousServer()
            Step.SECURITY -> when {
                draft.remote != null -> go(Step.LINK)
                draft.networkEdit -> exit()
                else -> go(Step.LOCAL)
            }
            Step.NETWORK -> go(draft.networkBack)
            else -> exit()
        }
    }

    fun stop() {
        search?.stop()
        search = null
        login?.onPause()
    }

    fun resume() {
        if (draft.step == Step.SEARCH && search == null && activity.canReachLocalHomes()) discover()
        login?.onResume()
    }

    fun release() {
        stop()
        activity.window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        main.removeCallbacksAndMessages(null)
        val web = login ?: return
        login = null
        (web.parent as? android.view.ViewGroup)?.removeView(web)
        Handler(Looper.getMainLooper()).post { web.destroy() }
    }
}
