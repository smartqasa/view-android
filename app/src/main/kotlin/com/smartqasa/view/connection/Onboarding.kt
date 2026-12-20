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
import com.smartqasa.view.core.linkOrigin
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
    private var shownNetwork: String? = null
    private val kiosk get() = draft.mode?.kiosk == true
    private val offline get() = activity.getSystemService(ConnectivityManager::class.java).activeNetwork == null
    private val denied = activity.registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        when (draft.step) {
            Step.SEARCH -> if (granted) discover() else manualAfterDenial()
            Step.MANUAL -> if (granted) submit() else manualAfterDenial()
            Step.CONFIRM_LOCAL -> if (granted) saveLocalAddress()
                else draft.fail(Problem.PERMISSION, Step.CONFIRM_LOCAL)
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
                action(R.id.next, R.string.next, true) { finish(null, null) }
            }
            Step.CONFIRM_LOCAL -> confirmLocal()
            Step.SECURITY -> security()
            Step.LINK -> linkChoice()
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
            draft.grant = null
            draft.authOrigin = null
            draft.security = null
            draft.setupNetwork = if (home.usesHttp) routes.activeNetwork else null
            draft.networkWarning = false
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

    // Capture an immutable policy for WebView and worker threads. Never move a login grant
    // between origins, even when the saved home has an approved HTTPS alternative.
    private fun loginTarget() = LoginRoute(routes, checkNotNull(draft.site),
        if (draft.reauth) checkNotNull(draft.saved) else null, draft.setupNetwork)

    private fun signIn() {
        val target = loginTarget()
        if (offline) return draft.fail(Problem.OFFLINE)
        val home = target.resolve() ?: return draft.fail(Problem.NETWORK)
        if (home.local && !activity.canReachLocalHomes()) return draft.fail(Problem.PERMISSION)
        draft.authOrigin = home.origin
        draft.grant = null
        draft.webhook = null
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
                        target.resolve()?.origin != home.origin -> draft.fail(Problem.NETWORK)
                        else -> authorize(target, home, code)
                    }
                }
            },
            permitted = { target.resolve()?.origin == home.origin },
        ).attach(web)
        loading(true)
        web.loadUrl(request.url)
    }

    private fun authorize(target: LoginRoute, site: Dashboard, code: String) {
        val api = HomeAssistant(site) { target.check(site) }
        draft.run(Step.LOGIN, { api.authorize(code) }) { grant ->
            if (target.resolve()?.origin != site.origin) return@run draft.fail(Problem.NETWORK)
            draft.grant = grant
            if (draft.legacySignIn) finish(draft.saved?.network, draft.saved?.remote)
            else if (grant.canRegister) draft.go(Step.NAME)
            else draft.go(Step.UNAVAILABLE)
        }
    }

    private fun failure() = page(draft.failure.title).apply {
        val interrupted = draft.failure == Problem.NETWORK && !draft.reauth && !draft.networkEdit
        if (interrupted) heading(R.string.setup_interrupted)
        copy(text(if (interrupted) R.string.setup_interrupted_detail else draft.failure.detail), R.color.error)
        draft.site?.let { copy(it.origin) }
        action(R.id.retry, R.string.retry, true) {
            val site = draft.site
            if (!draft.reauth && !draft.networkEdit && site?.usesHttp == true &&
                draft.retry == Step.LOGIN && loginTarget().resolve() == null) {
                connect(site, draft.fromManual)
            } else go(draft.retry)
        }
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
            val target = loginTarget()
            val selected = target.resolve()
            if (selected == null || selected.origin != draft.authOrigin) {
                draft.fail(Problem.NETWORK)
                return@action
            }
            val api = HomeAssistant(selected) { target.check(selected) }
            val id = store.installationId(original.origin)
            draft.run(Step.NAME, { api.register(grant, name, id) }) {
                if (target.resolve()?.origin != selected.origin) draft.fail(Problem.NETWORK)
                else draft.registered(it, ::finish)
            }
        }
        reporting.setOnCheckedChangeListener { _, checked ->
            draft.reports = checked
            register.setText(registerLabel())
        }
        privacy()
    }

    private fun security() = page(R.string.connection_security).apply {
        copy(activity.getString(R.string.http_security_intro, checkNotNull(draft.site).origin))
        val choices = securityLevels(draft.security)
        fun label() = if (draft.security == HttpSecurity.LESS_SECURE) R.string.allow_any else R.string.next
        val next = action(R.id.next, label(), true) {
            if (draft.security == null) return@action
            if (draft.remote != null) go(Step.LINK) else chooseLocal(withLink = false)
        }
        next.isEnabled = draft.security != null
        choices.setOnCheckedChangeListener { _, id ->
            draft.security = when (id) {
                R.id.mostSecure -> HttpSecurity.MOST_SECURE
                R.id.lessSecure -> HttpSecurity.LESS_SECURE
                else -> null
            }
            next.isEnabled = draft.security != null
            next.setText(label())
        }
        link(R.id.back, R.string.go_back) { back() }
    }

    private fun chooseLocal(withLink: Boolean) {
        draft.auto = withLink
        draft.networkWarning = false
        when {
            draft.site?.usesHttp == true && draft.security == null -> go(Step.SECURITY)
            draft.security == HttpSecurity.LESS_SECURE ->
                finish(HomeNetwork.LESS_SECURE, draft.remote.takeIf { withLink })
            withLink || draft.site?.usesHttp == true -> go(Step.NETWORK)
            else -> finish(null, null)
        }
    }

    private fun linkChoice() = page(R.string.link_title).apply {
        val unrestricted = draft.security == HttpSecurity.LESS_SECURE
        copy(activity.getString(if (unrestricted) R.string.controls_link_info else R.string.link_info, draft.remote))
        val saved = draft.saved
        if (draft.networkEdit && saved != null && saved.canFindInternal) {
            action(R.id.internalAddress, R.string.find_internal) {
                if (saved.network != routes.currentFor(saved.network)) return@action draft.fail(Problem.NETWORK, Step.LINK)
                draft.run(Step.LINK, { saved.internalAddress(routes) }) {
                    draft.localCandidate = it
                    draft.go(Step.CONFIRM_LOCAL)
                }
            }
        }
        action(R.id.linkChoice, if (unrestricted) R.string.controls_link else R.string.auto_link, true) {
            chooseLocal(withLink = true)
        }
        action(R.id.alwaysLink, R.string.use_link) { finish(null, draft.remote) }
        link(R.id.onlyHome, R.string.only_local) { chooseLocal(withLink = false) }
        if (draft.site?.usesHttp == true) link(R.id.back, R.string.go_back) { back() }
    }

    private fun confirmLocal() = page(R.string.http_title).apply {
        val saved = checkNotNull(draft.saved)
        val candidate = checkNotNull(draft.localCandidate)
        copy(activity.getString(R.string.http_warning, candidate.origin))
        copy(text(R.string.internal_detail))
        action(R.id.acceptInternal, R.string.http_accept, true) {
            if (saved.network != routes.currentFor(saved.network)) return@action draft.fail(Problem.NETWORK, Step.LINK)
            if (Build.VERSION.SDK_INT >= 37 && !activity.canReachLocalHomes()) {
                denied.launch(Manifest.permission.ACCESS_LOCAL_NETWORK)
            } else saveLocalAddress()
        }
        link(R.id.onlyHome, R.string.go_back) { go(Step.LINK) }
    }

    private fun saveLocalAddress() {
        val saved = checkNotNull(draft.saved)
        val candidate = checkNotNull(draft.localCandidate)
        fun ready(): Boolean {
            if (saved.network != routes.currentFor(saved.network)) draft.fail(Problem.NETWORK, Step.LINK)
            else if (!activity.canReachLocalHomes()) draft.fail(Problem.PERMISSION, Step.CONFIRM_LOCAL)
            else return true
            return false
        }
        if (!ready()) return
        draft.run(Step.LINK, { saved.forInternalAddress(candidate) }) { updated ->
            if (!ready()) return@run
            if (!store.rememberLocalAlias(saved, candidate)) return@run draft.fail(Problem.LOCAL_ADDRESS, Step.LINK)
            draft.result = updated
            go(Step.DONE)
        }
    }

    private fun network() = page(R.string.network_title).apply {
        val site = checkNotNull(draft.site)
        if (site.usesHttp) copy(activity.getString(R.string.http_network, site.origin), R.color.warning)
        val current = routes.forSetup()
        shownNetwork = current
        fun trust(id: String) {
            if (routes.forSetup() != id) return render()
            finish(id, draft.remote.takeIf { draft.auto })
        }
        when {
            current == HomeNetwork.VPN -> {
                copy(text(R.string.vpn_detail))
                action(R.id.homeVpn, R.string.trust_vpn, true) { trust(current) }
            }
            current == HomeNetwork.ETHERNET -> {
                copy(text(R.string.wired_detail))
                action(R.id.homeEthernet, R.string.trust_ethernet, true) { trust(current) }
            }
            else -> {
                copy(text(R.string.network_detail))
                if (current?.startsWith(HomeNetwork.WIFI) == true) {
                    button(R.id.homeWifi, activity.getString(R.string.trust_wifi, current.removePrefix(HomeNetwork.WIFI)), true) {
                        trust(current)
                    }
                } else {
                    if (draft.networkWarning) copy(text(R.string.ssid_missing), R.color.warning)
                    action(R.id.homeWifi, R.string.ssid_permission, true) {
                        location.launch(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION))
                    }
                }
            }
        }
        link(R.id.back, R.string.go_back) { back() }
    }

    fun checkRoute() {
        if (draft.step == Step.NETWORK) {
            if (shownNetwork != routes.forSetup()) render()
            return
        }
        if (draft.networkEdit || draft.webhook != null) return
        when (draft.step) {
            Step.LOGIN, Step.CHECKING, Step.NAME -> Unit
            else -> return
        }
        val origin = draft.authOrigin ?: return
        if (loginTarget().resolve()?.origin != origin) {
            draft.grant = null
            draft.fail(Problem.NETWORK)
        }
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
        if (home.usesHttp && !HomeNetwork.hasSecurityChoice(policy) && linkOrigin(remote) == null) {
            draft.fail(Problem.NETWORK, Step.SECURITY)
            return
        }
        // Changing only the network leaves both approved origins untouched. Keep the
        // sealed credentials and registration verbatim, including for older profiles.
        if (edit && saved != null && saved.dashboard.origin == home.origin && saved.remote == remote) {
            draft.result = saved.copy(network = policy)
            go(Step.DONE)
            return
        }
        val reports = if (edit) saved?.reports == true else draft.reports
        val retry = when {
            home.usesHttp && !draft.reauth -> Step.SECURITY
            !edit -> Step.LOGIN
            draft.remote != null -> Step.LINK
            else -> Step.NETWORK
        }
        draft.run(retry, {
            val secret = when {
                grant != null -> grant.refresh
                edit && saved?.credential == "" -> null
                edit && !saved?.credential.isNullOrBlank() ->
                    Vault.open(saved.credential, saved.dashboard.origin, saved.remote)
                else -> {
                    check(edit)
                    null
                }
            }
            val credential = secret?.let { Vault.seal(it, home.origin, remote) }
                ?: saved?.credential?.takeIf { edit && it.isEmpty() }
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
            Step.LOGIN, Step.NAME, Step.UNAVAILABLE, Step.ERROR, Step.CHECKING, Step.SECURITY, Step.LOCAL -> previousServer()
            Step.LINK -> if (draft.site?.usesHttp == true) go(Step.SECURITY) else previousServer()
            Step.NETWORK -> when {
                draft.remote != null -> go(Step.LINK)
                draft.site?.usesHttp == true -> go(Step.SECURITY)
                else -> previousServer()
            }
            Step.CONFIRM_LOCAL -> go(Step.LINK)
            else -> exit()
        }
    }

    fun background() {
        if (login != null && draft.authOrigin?.startsWith("http://") == true) {
            draft.fail(Problem.NETWORK)
        } else stop()
    }

    private fun stop() {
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
        web.stopLoading()
        (web.parent as? android.view.ViewGroup)?.removeView(web)
        Handler(Looper.getMainLooper()).post { web.destroy() }
    }
}
