package com.smartqasa.view.connection

import android.Manifest
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.View
import android.webkit.WebView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.smartqasa.view.Configuration
import com.smartqasa.view.Product
import com.smartqasa.view.R
import com.smartqasa.view.SettingsStore
import com.smartqasa.view.browser.DashboardClient
import com.smartqasa.view.browser.Problem
import com.smartqasa.view.core.Authorization
import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.core.HomeNetwork
import com.smartqasa.view.core.NearbyHome
import com.smartqasa.view.core.linkOrigin
import com.smartqasa.view.databinding.SignInBinding
import com.smartqasa.view.databinding.DiscoveredHomeBinding
import com.smartqasa.view.discovery.HomeSearch
import com.smartqasa.view.discovery.canReachLocalHomes
import com.smartqasa.view.fitScreen
import com.smartqasa.view.MainActivity
import com.smartqasa.view.kiosk.SETTINGS_TIMEOUT_MS
import com.smartqasa.view.mobile.AlertOptions
import com.smartqasa.view.mobile.ManagedDevice
import com.smartqasa.view.mobile.LocationSharing
import com.smartqasa.view.showPrivacyPolicy
import com.smartqasa.view.signInHelp

internal class Onboarding(
    private val activity: AppCompatActivity,
    private val draft: SetupState,
    private val routes: HomeRoutes,
    private val cancel: (returnToMenu: Boolean) -> Unit,
    private val complete: (Configuration) -> Unit,
) {
    private val store = SettingsStore(activity.applicationContext)
    private val main = Handler(Looper.getMainLooper())
    private val expireEditor = Runnable {
        draft.clear()
        cancel(false)
    }

    fun addressInteraction() {
        if (kiosk && draft.external != null) {
            main.removeCallbacks(expireEditor)
            main.postDelayed(expireEditor, SETTINGS_TIMEOUT_MS)
        }
    }

    private var search: HomeSearch? = null
    private var foundSheet: BottomSheetDialog? = null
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
            Step.INTERNAL -> if (draft.external != null && draft.localCandidate != null) {
                AddressEditor(activity, draft, routes, ::back).localPermissionResult(granted)
            }
            else -> Unit
        }
    }
    private val location = activity.registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        when (draft.step) {
            Step.NETWORK -> {
                draft.networkWarning = routes.forSetup()?.startsWith(HomeNetwork.WIFI) != true
                render()
            }
            Step.LOCATION -> {
                if (LocationSharing.permitted(activity) && !LocationSharing.background(activity)) go(Step.BACKGROUND)
                else draft.afterLocation(LocationSharing.permitted(activity), ::finish)
            }
            else -> Unit
        }
    }
    private val backgroundLocation = activity.registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (draft.step == Step.BACKGROUND) draft.afterLocation(LocationSharing.permitted(activity), ::finish)
    }

    private fun requestLocation() =
        location.launch(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION))

    private fun text(id: Int) = activity.getString(id)
    private fun page(id: Int) = Page(activity, id)
    private fun Page.help() = link(R.id.help, R.string.help) { activity.signInHelp(kiosk) }
    private fun Page.privacy() = link(R.id.privacyPolicy, R.string.privacy_policy) { activity.showPrivacyPolicy() }
    private fun go(next: Step) = draft.go(next)
    val active get() = draft.step != null

    fun start(saved: Configuration? = null, networkOnly: Boolean = false, signInAgain: Boolean = false,
        locationOnly: Boolean = false) {
        draft.start(saved, networkOnly, signInAgain, locationOnly, store.profile())
    }

    fun pair(saved: Configuration) = draft.pair(saved)

    fun startAddress(saved: Configuration, field: Int) {
        if (!saved.canEditServer) return
        draft.clear()
        draft.mode = saved.display
        draft.saved = saved
        draft.networkEdit = true
        draft.site = saved.dashboard
        draft.remote = saved.remote
        draft.external = ExternalDraft(saved)
        draft.internalText = saved.internalOrigin ?: saved.dashboard.takeIf { it.local }?.origin.orEmpty()
        draft.homeRule = saved.network?.takeIf(HomeNetwork::trusted)
        draft.editHomeNetwork = field == R.id.homeNetwork
        go(when (field) {
            R.id.homeNetwork -> Step.NETWORK
            R.id.editInternal -> Step.INTERNAL
            else -> Step.EXTERNAL
        })
    }

    fun render() {
        release()
        if (kiosk && draft.external != null) {
            activity.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
            addressInteraction()
        }
        when (draft.step) {
            Step.WELCOME -> welcome()
            Step.LEARN -> learn()
            Step.SEARCH -> if (activity.canReachLocalHomes()) discover() else {
                page(R.string.search_title).progress()
                denied.launch(Manifest.permission.ACCESS_LOCAL_NETWORK)
            }
            Step.MANUAL -> manual()
            Step.LOGIN -> signIn()
            Step.CHECKING -> page(R.string.checking).progress()
            Step.ERROR -> failure()
            Step.DASHBOARD -> page(R.string.dashboard_only).apply {
                copy(text(R.string.dashboard_only_info))
                if (draft.saved == null && store.unconfigured && Product.managed && kiosk &&
                    ManagedDevice(activity).canUpdateView())
                    initialOvernight(activity, draft)
                action(R.id.next, R.string.open_dashboard, true) {
                    draft.reports = false
                    draft.afterLocation(false, ::finish)
                }
            }
            Step.NAME -> nameDevice()
            Step.LOCAL -> page(R.string.local_title).apply {
                copy(text(R.string.local_info))
                draft.remote?.let { link ->
                    val label = if (!Product.kiosk && !kiosk) R.string.external_auto else R.string.offer_cloud
                    checkOption(R.id.useCloud, activity.getString(label, link), draft.auto)
                        .setOnCheckedChangeListener { _, checked -> draft.auto = checked }
                }
                action(R.id.next, R.string.got_it, true) {
                    if (draft.installId.isNullOrBlank()) draft.fail(Problem.REGISTRATION)
                    else go(Step.LOCATION)
                }
            }
            Step.LOCATION -> sharing()
            Step.BACKGROUND -> backgroundChoice()
            Step.EXTERNAL -> AddressEditor(activity, draft, routes, ::back).external()
            Step.INTERNAL -> AddressEditor(activity, draft, routes, ::back).internalAddress {
                denied.launch(Manifest.permission.ACCESS_LOCAL_NETWORK)
            }
            Step.CONFIRM_LOCAL -> confirmLocal()
            Step.SECURITY -> security()
            Step.NETWORK -> network()
            Step.DONE -> {
                val result = if (draft.reauth) {
                    val verified = draft.renewedCredential ?: return draft.fail(Problem.SESSION)
                    val saved = draft.saved ?: return draft.fail(Problem.SESSION)
                    if (draft.authOrigin == null || loginTarget().resolve()?.origin != draft.authOrigin)
                        return draft.fail(Problem.NETWORK, Step.LOGIN)
                    store.afterSignIn(saved, verified)
                        ?: return draft.fail(Problem.SESSION, Step.LOGIN)
                } else checkNotNull(draft.result)
                fun finishSetup(home: Configuration) {
                    if (draft.pairing || draft.grant != null) {
                        RegistrationLabels(activity).save(home, draft.grant, draft.name.takeUnless { draft.reauth })
                    }
                    draft.clear()
                    complete(home)
                }
                if (draft.saved == null && store.firstManagedSetup(result)) {
                    reviewManagedAccess(activity, draft, result, routes, ::finishSetup)
                } else if (draft.dashboardOnly && !result.registered && draft.saved == null &&
                    store.firstSetup(result) && Product.managed && result.display.kiosk &&
                    ManagedDevice(activity).canUpdateView()) {
                    finishSetup(result.copy(overnight = draft.automaticUpdates))
                } else if (draft.saved == null && store.firstSetup(result) && result.registered &&
                    draft.managedChoices != null) {
                    val selected = draft.managedChoices.orEmpty().intersect(InitialAccess.standardGrants())
                    finishSetup(InitialAccess.apply(activity, result, selected, draft.messages))
                } else finishSetup(result)
            }
            null -> Unit
        }
    }

    private fun welcome() = page(R.string.welcome).apply {
        copy(text(R.string.welcome_info))
        copy(text(R.string.welcome_connection))
        action(R.id.search, R.string.connect_server, true) {
            draft.denied = false
            val manager = activity.getSystemService(ConnectivityManager::class.java)
            val cellularOnly = manager.activeNetwork?.let(manager::getNetworkCapabilities)?.run {
                hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) &&
                    !hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
                    !hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) &&
                    !hasTransport(NetworkCapabilities.TRANSPORT_VPN)
            } == true
            draft.manualParent = if (cellularOnly) Step.WELCOME else Step.SEARCH
            go(if (cellularOnly) Step.MANUAL else Step.SEARCH)
        }
        link(R.id.learn, R.string.learn_more) { go(Step.LEARN) }
    }

    private fun learn() = page(R.string.intro).apply {
        copy(text(R.string.learn_detail))
        action(R.id.manual, R.string.manual, true) {
            draft.manualParent = Step.LEARN
            draft.denied = false
            go(Step.MANUAL)
        }
        help()
        privacy()
        link(R.id.back, R.string.go_back, ::back)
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
        var offered: String? = null
        var reviewing: String? = null
        fun review(home: NearbyHome) {
            val sheet = showHome(home) ?: return
            reviewing = home.address
            // The sheet already shows the address. Restore the list if the user swipes it away.
            list.isVisible = false
            sheet.setOnDismissListener {
                if (foundSheet === sheet) {
                    foundSheet = null
                    reviewing = null
                    list.isVisible = true
                }
            }
        }
        fun update(homes: List<NearbyHome>, finished: Boolean, failed: Boolean) {
            val single = homes.singleOrNull()
            if (reviewing != null && homes.none { it.address == reviewing }) foundSheet?.dismiss()
            if (offered != single?.address) {
                foundSheet?.dismiss()
                offered = single?.address
                if (single != null) review(single)
            }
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
                    review(home)
                }
            }
        }
        var homes = emptyList<NearbyHome>()
        search = HomeSearch(activity, { found ->
            homes = found
            update(homes, false, false)
        }) { failed -> update(homes, true, failed) }.also { it.start() }
    }

    private fun showHome(home: NearbyHome): BottomSheetDialog? {
        val site = Dashboard.forSetup(home.address) ?: return null
        val network = routes.activeNetwork
        val sheet = BottomSheetDialog(activity)
        val ui = DiscoveredHomeBinding.inflate(activity.layoutInflater)
        ui.homeName.text = home.name
        ui.homeAddress.text = site.origin
        ui.homeWarning.setText(if (site.usesHttp) R.string.found_http else R.string.found_secure)
        ui.connectHome.setOnClickListener {
            sheet.dismiss()
            if (network == null || network != routes.activeNetwork) render()
            else connect(site, manual = false, reviewed = true)
        }
        sheet.setContentView(ui.root)
        foundSheet?.dismiss()
        foundSheet = sheet
        sheet.show()
        return sheet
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

    private fun connect(home: Dashboard, manual: Boolean, reviewed: Boolean = false) {
        fun proceed() {
            // Selecting the current home again from Change server is a login renewal too.
            val existing = draft.saved
            if (existing?.installId != null && routes.resolve(existing)?.origin == home.origin &&
                !store.revoked(existing.installId)) {
                draft.start(existing, signInAgain = true)
                return
            }
            draft.fromManual = manual
            if (draft.site?.origin != home.origin) {
                val saved = draft.saved
                draft.reports = if (saved?.installId != null &&
                    (saved.dashboard.origin == home.origin || saved.remote == home.origin)) saved.reports else true
            }
            draft.installId = null
            draft.grant = null
            draft.shareLocation = false
            draft.authOrigin = null
            draft.security = null
            draft.setupNetwork = if (home.usesHttp) routes.activeNetwork else null
            draft.networkWarning = false
            draft.site = home
            draft.remote = null
            draft.auto = false
            go(Step.LOGIN)
        }
        if (reviewed || manual && !home.usesHttp) return proceed()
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
        draft.renewedCredential = null
        draft.dashboardOnly = false
        draft.installId = null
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
        val saved = draft.saved?.takeIf { draft.reauth }
        draft.run(Step.LOGIN, {
            val grant = api.authorize(code)
            val renewal = saved?.let {
                Session.guarded(it, site) { target.check(site) }.verifySignIn(routes.app, grant.access)
                Vault.seal(grant.refresh, it.dashboard.origin, it.remote, it.internalOrigin)
            }
            grant to renewal
        }) { (grant, renewal) ->
            if (target.resolve()?.origin != site.origin) return@run draft.fail(Problem.NETWORK)
            draft.grant = grant
            if (renewal != null) {
                draft.renewedCredential = renewal
                draft.go(Step.DONE)
            } else {
                draft.dashboardOnly = grant.dashboardOnly
                draft.go(if (grant.dashboardOnly) Step.DASHBOARD else Step.NAME)
            }
        }
    }

    private fun failure() = page(draft.failure.title).apply {
        val interrupted = draft.failure == Problem.NETWORK && !draft.pairing && !draft.reauth && !draft.networkEdit
        if (interrupted) heading(R.string.setup_interrupted)
        copy(text(if (interrupted) R.string.setup_interrupted_detail else draft.failure.detail), R.color.error)
        draft.site?.let { copy(it.origin) }
        action(R.id.retry, R.string.retry, true) {
            val site = draft.site
            if (!draft.pairing && !draft.reauth && !draft.networkEdit && site?.usesHttp == true &&
                draft.retry == Step.LOGIN && loginTarget().resolve() == null) {
                connect(site, draft.fromManual)
            } else go(draft.retry)
        }
        if (!draft.pairing && !draft.reauth && !draft.networkEdit) action(R.id.manual, R.string.manual) {
            draft.grant = null
            draft.manual = draft.site?.url.orEmpty()
            go(Step.MANUAL)
        }
        help()
    }

    private fun nameDevice() = page(R.string.device_title).apply {
        draft.suggestPhoneName(activity)
        copy(text(R.string.device_info))
        val input = input(R.id.name, R.string.device_label, draft.name, false) { draft.name = it }
        val reporting = checkReports(draft.reports)
        copy(text(R.string.report_detail))
        val capture = if (draft.saved == null && store.unconfigured && kiosk == Product.kiosk &&
            !ManagedDevice(activity).isOwner()) {
            if (draft.site?.usesHttp == true) copy(text(R.string.initial_http))
            InitialAccess(activity, this, draft, InitialAccess.standardGrants()).common(draft.reports)
        } else null
        fun registerLabel() = if (draft.reports) R.string.register_with_status else R.string.register_device
        val register = action(R.id.next, registerLabel(), true) {
            val name = draft.name.trim()
            if (name.isBlank() || name.length > 80) {
                input.error = text(R.string.device_name_error)
                return@action
            }
            val original = checkNotNull(draft.site)
            val saved = draft.saved?.takeIf { draft.pairing }
            val target = LoginRoute(routes, original, saved, draft.setupNetwork)
            val selected = target.resolve()
            val access = if (saved == null) checkNotNull(draft.grant).access else null
            fun approved() = selected != null && target.resolve()?.origin == selected.origin &&
                if (saved == null) selected.origin == draft.authOrigin
                else store.read()?.let { saved.sameDelivery(it) && !it.registered &&
                    it.reportRoute(routes.currentFor(it.network))?.origin == selected.origin } == true
            if (selected == null || !approved()) {
                draft.fail(if (saved != null) Problem.PAIR_NETWORK else Problem.NETWORK,
                    if (saved != null) Step.NAME else Step.LOGIN)
                return@action
            }
            val session = Session.guarded(saved ?: Configuration(original, checkNotNull(draft.mode)), selected) {
                target.check(selected)
                if (!approved()) throw ConnectionFailure(Problem.NETWORK)
            }
            draft.run(Step.NAME, { session.enroll(routes.app, original.origin, name, access) }) { result ->
                if (!approved()) draft.fail(Problem.NETWORK, if (saved != null) Step.NAME else Step.LOGIN)
                else if (saved == null) draft.registered(result, ::finish)
                else {
                    val updated = saved.copy(installId = result.installId, reports = draft.reports,
                        commands = false, remoteDisplay = false, remoteAudio = false, remoteUpdates = false, remoteReboot = false,
                        capture = false, localAccess = false, shareLocation = false)
                    fun completePairing(home: Configuration) {
                        if (!approved()) return draft.fail(Problem.NETWORK, Step.NAME)
                        AlertOptions(routes.app).offerAfterLoad(home)
                        draft.result = home
                        go(Step.DONE)
                    }
                    val link = linkOrigin(result.remote)
                    if (!kiosk && !Product.kiosk && original.local && link != null &&
                        saved.remote == null && link != original.origin && link != saved.internalOrigin) {
                        draft.run(Step.NAME, { updated.forRemoteAddress(link, always = false) }, ::completePairing)
                    } else completePairing(updated)
                }
            }
        }
        reporting.setOnCheckedChangeListener { _, checked ->
            draft.reports = checked
            capture?.isEnabled = checked
            if (!checked) capture?.isChecked = false
            register.setText(registerLabel())
        }
        privacy()
    }

    private fun sharing() = page(R.string.share_title).apply {
        val site = checkNotNull(draft.site)
        copy(activity.getString(R.string.share_detail, text(R.string.app_name)))
        val destination = draft.remote?.takeIf { draft.auto || draft.locationEdit } ?: site.origin
        copy(activity.getString(R.string.share_destination, destination))
        if (site.usesHttp) copy(text(R.string.share_http), R.color.warning)
        if (draft.locationEdit && draft.saved?.let { it.httpOnly && !HomeNetwork.trusted(it.network) } == true)
            copy(text(R.string.location_paused), R.color.warning)
        action(R.id.shareLocation, R.string.share_location, true) {
            when {
                !LocationSharing.permitted(activity) -> requestLocation()
                !LocationSharing.background(activity) -> go(Step.BACKGROUND)
                else -> draft.afterLocation(true, ::finish)
            }
        }
        link(R.id.skipLocation, R.string.skip_location) { draft.afterLocation(false, ::finish) }
        privacy()
    }

    private fun backgroundChoice() = page(R.string.background_title).apply {
        val label = if (Build.VERSION.SDK_INT >= 30) activity.packageManager.backgroundPermissionOptionLabel
            else text(R.string.allow_background)
        copy(activity.getString(R.string.background_detail, label))
        action(R.id.allowBackground, R.string.allow_background, true) {
            if (Build.VERSION.SDK_INT >= 29) backgroundLocation.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
            else draft.afterLocation(LocationSharing.permitted(activity), ::finish)
        }
        link(R.id.skipBackground, R.string.foreground_only) { draft.afterLocation(LocationSharing.permitted(activity), ::finish) }
    }

    private fun security() = (if (draft.networkEdit) Page(activity, R.string.connection_security, ::back)
        else page(R.string.security_title)).apply {
        val saved = draft.saved?.takeIf { draft.networkEdit }
        val local = if (saved != null) saved.localHttp else draft.site
        if (saved != null && saved.canEditServer && (saved.remote ?: saved.primaryExternal) != null &&
            (saved.dashboard.local || saved.internalOrigin != null) && HomeNetwork.trusted(saved.network)) {
            switchOption(R.id.alwaysLink, R.string.use_link, saved.alwaysRemote)
                .setOnCheckedChangeListener { _, checked ->
                    if (draft.step == Step.SECURITY && store.read()?.sameDelivery(saved) == true) {
                        draft.result = saved.copy(alwaysRemote = checked)
                        go(Step.DONE)
                    }
                }
        }
        if (local == null || !local.usesHttp) {
            copy(text(R.string.secure_only_detail))
            if (saved?.canEditServer == true)
                action(R.id.homeNetwork, R.string.home_network_label) { startAddress(saved, R.id.homeNetwork) }
            return@apply
        }
        heading(R.string.security_title)
        serverAddress(local.origin)
        copy(text(R.string.http_security_intro))
        val choices = securityLevels(draft.security)
        if (draft.remote != null && (draft.auto || draft.networkEdit) || saved?.primaryExternal != null) copy(text(R.string.external_less))
        val paused = if (draft.shareLocation && !draft.auto)
            copy(text(R.string.location_paused), R.color.warning).apply {
                isVisible = draft.security == HttpSecurity.LESS_SECURE
            } else null
        fun label() = if (draft.security == HttpSecurity.LESS_SECURE) R.string.allow_any else R.string.next
        val next = action(R.id.next, label(), true) {
            if (draft.security == null) return@action
            chooseLocal(withLink = draft.auto || (draft.networkEdit && draft.remote != null))
        }
        next.isEnabled = draft.security != null
        choices.setOnCheckedChangeListener { _, id ->
            draft.security = when (id) {
                R.id.mostSecure -> HttpSecurity.MOST_SECURE
                R.id.lessSecure -> HttpSecurity.LESS_SECURE
                else -> null
            }
            next.isEnabled = draft.security != null
            paused?.isVisible = draft.security == HttpSecurity.LESS_SECURE
            next.setText(label())
        }
        if (!draft.networkEdit) link(R.id.back, R.string.go_back) { back() }
    }

    private fun chooseLocal(withLink: Boolean) {
        draft.auto = withLink
        draft.networkWarning = false
        when {
            draft.site?.usesHttp == true && draft.security == null -> go(Step.SECURITY)
            draft.security == HttpSecurity.LESS_SECURE ->
                finish(HomeNetwork.LESS_SECURE, draft.remote.takeIf { withLink })
            withLink || draft.site?.usesHttp == true || draft.networkEdit -> go(Step.NETWORK)
            else -> finish(null, null)
        }
    }

    private fun confirmLocal() = page(R.string.verify_server).apply {
        val saved = checkNotNull(draft.saved)
        val candidate = checkNotNull(draft.localCandidate)
        if (candidate.usesHttp) {
            heading(R.string.http_title)
            copy(activity.getString(R.string.http_warning, candidate.origin), R.color.warning)
            copy(text(R.string.internal_controls))
        } else copy(candidate.origin)
        copy(activity.getString(R.string.internal_detail, saved.remote ?: saved.dashboard.origin))
        action(R.id.acceptInternal, if (candidate.usesHttp) R.string.http_accept else R.string.save_changes, true) {
            if (draft.homeRule != routes.currentFor(draft.homeRule)) return@action draft.fail(Problem.NETWORK, Step.INTERNAL)
            if (candidate.local && Build.VERSION.SDK_INT >= 37 && !activity.canReachLocalHomes()) {
                denied.launch(Manifest.permission.ACCESS_LOCAL_NETWORK)
            } else saveLocalAddress()
        }
        link(R.id.back, R.string.go_back) { go(Step.INTERNAL) }
    }

    private fun saveLocalAddress() {
        val saved = checkNotNull(draft.saved)
        val candidate = checkNotNull(draft.localCandidate)
        val home = saved.copy(network = draft.homeRule)
        fun ready(): Boolean {
            if (store.read()?.sameDelivery(saved) != true || !home.canFindInternal || home.network != routes.currentFor(home.network))
                draft.fail(Problem.NETWORK, Step.INTERNAL)
            else if (candidate.local && !activity.canReachLocalHomes()) draft.fail(Problem.PERMISSION, Step.CONFIRM_LOCAL)
            else return true
            return false
        }
        if (!ready()) return
        draft.run(Step.INTERNAL, { home.forInternalAddress(candidate) }) { updated ->
            if (!ready()) return@run
            draft.result = updated
            go(Step.DONE)
        }
    }

    private fun network() = page(R.string.network_title).apply {
        val site = checkNotNull(draft.site)
        val current = routes.forSetup()
        val local = draft.saved?.localHttp?.takeIf { draft.networkEdit } ?: site
        if (local.usesHttp && current?.startsWith(HomeNetwork.WIFI) != true) {
            copy(activity.getString(R.string.http_network, local.origin), R.color.warning)
        }
        shownNetwork = current
        fun trust(id: String) {
            if (routes.forSetup() != current) {
                draft.wifiName = null
                return render()
            }
            if (draft.external != null) {
                val saved = checkNotNull(draft.saved)
                if (store.read()?.sameDelivery(saved) != true) return draft.fail(Problem.NETWORK, Step.NETWORK)
                draft.homeRule = id
                if (draft.editHomeNetwork) {
                    draft.result = saved.copy(network = id)
                    go(Step.DONE)
                } else go(Step.INTERNAL)
                return
            }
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
                    val name = draft.wifiName ?: current.removePrefix(HomeNetwork.WIFI)
                    val field = input(R.id.wifiName, R.string.wifi_label, name, false) { draft.wifiName = it }
                    copy(text(R.string.wifi_warning), R.color.warning)
                    action(R.id.homeWifi, R.string.next, true) {
                        val rule = HomeNetwork.wifi(draft.wifiName ?: name)
                        if (rule == null) field.error = text(R.string.wifi_invalid)
                        else trust(rule)
                    }
                } else {
                    if (draft.networkWarning) copy(text(R.string.ssid_missing), R.color.warning)
                    action(R.id.homeWifi, R.string.ssid_permission, true) { requestLocation() }
                }
            }
        }
        if (draft.auto && draft.remote != null && !draft.networkEdit) {
            copy(text(R.string.external_disabled))
            action(R.id.alwaysLink, R.string.use_link) { finish(null, draft.remote) }
        }
        link(R.id.back, R.string.go_back) { back() }
    }

    fun checkRoute() {
        if (draft.step == Step.NETWORK) {
            if (shownNetwork != routes.forSetup()) {
                draft.wifiName = null
                render()
            }
            return
        }
        if (draft.pairing || draft.networkEdit || draft.installId != null) return
        when (draft.step) {
            Step.LOGIN, Step.CHECKING, Step.NAME, Step.DASHBOARD -> Unit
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
        val registration = draft.installId
        val shareLocation = draft.shareLocation
        if (!edit && registration.isNullOrBlank() && !(draft.dashboardOnly && grant?.dashboardOnly == true &&
                draft.authOrigin == home.origin && !draft.reports && !shareLocation)) {
            draft.fail(Problem.REGISTRATION, Step.LOGIN)
            return
        }
        if (home.usesHttp && !HomeNetwork.hasSecurityChoice(policy) && externalOrigin(remote) == null) {
            draft.fail(Problem.NETWORK, Step.SECURITY)
            return
        }
        // Only the address editor changes saved origins. A network edit keeps the same registration.
        if (edit) {
            if (saved == null || store.read()?.sameDelivery(saved) != true)
                return draft.fail(Problem.NETWORK, Step.NETWORK)
            draft.result = saved.copy(network = policy)
            go(Step.DONE)
            return
        }
        val reports = draft.reports
        val retry = if (home.usesHttp) Step.SECURITY else Step.LOGIN
        draft.run(retry, {
            val credential = Vault.seal(checkNotNull(grant).refresh, home.origin, remote)
            Configuration(home, mode, credential, policy, remote, registration,
                reports, beta = saved?.beta == true, overnight = saved?.overnight == true,
                shareLocation = shareLocation, cloud = remote != null)
        }) {
            if (it.registered) AlertOptions(routes.app).offerAfterLoad(it)
            draft.result = it
            draft.go(Step.DONE)
        }
    }

    fun back() {
        fun exit() {
            draft.clear()
            cancel(true)
        }
        fun previousServer() {
            draft.grant = null
            if (draft.pairing || draft.reauth || draft.networkEdit) exit()
            else go(if (draft.fromManual) Step.MANUAL else Step.SEARCH)
        }
        when (draft.step) {
            Step.WELCOME -> exit()
            Step.LEARN, Step.SEARCH -> go(Step.WELCOME)
            Step.MANUAL -> go(if (draft.denied) Step.WELCOME else draft.manualParent)
            Step.LOGIN, Step.NAME, Step.LOCAL, Step.DASHBOARD -> previousServer()
            Step.SECURITY -> if (draft.networkEdit) exit() else go(if (draft.dashboardOnly) Step.DASHBOARD else Step.LOCATION)
            Step.BACKGROUND -> go(Step.LOCATION)
            Step.LOCATION -> if (draft.locationEdit || draft.site?.local != true) exit() else go(Step.LOCAL)
            Step.ERROR, Step.CHECKING -> when {
                draft.external != null -> go(draft.retry)
                draft.networkEdit -> exit()
                else -> previousServer()
            }
            Step.NETWORK -> when {
                draft.editHomeNetwork -> exit()
                draft.external != null -> go(Step.INTERNAL)
                draft.networkEdit -> go(Step.SECURITY)
                draft.site?.usesHttp == true -> go(Step.SECURITY)
                draft.auto && draft.site?.local == true -> go(Step.LOCATION)
                else -> previousServer()
            }
            Step.CONFIRM_LOCAL -> go(Step.INTERNAL)
            else -> exit()
        }
    }

    fun background() {
        if (login != null && draft.authOrigin?.startsWith("http://") == true) {
            draft.fail(Problem.NETWORK)
        } else stop()
    }

    private fun stop() {
        foundSheet?.dismiss()
        foundSheet = null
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
        if ((activity as? MainActivity)?.appLock?.enabled != true) {
            activity.window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        }
        main.removeCallbacksAndMessages(null)
        val web = login ?: return
        login = null
        web.stopLoading()
        (web.parent as? android.view.ViewGroup)?.removeView(web)
        Handler(Looper.getMainLooper()).post { web.destroy() }
    }
}
