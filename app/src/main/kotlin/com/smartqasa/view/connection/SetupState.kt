package com.smartqasa.view.connection

import android.net.Network
import android.os.Build
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.smartqasa.view.Configuration
import com.smartqasa.view.ManagedGrant
import com.smartqasa.view.Product
import com.smartqasa.view.browser.Problem
import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.core.DisplayMode
import com.smartqasa.view.core.HomeNetwork
import com.smartqasa.view.core.linkOrigin
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal enum class Step {
    WELCOME, SEARCH, MANUAL, LOGIN, CHECKING, ERROR, DASHBOARD, NAME, LOCAL, SECURITY, LINK, NETWORK,
    LOCATION, BACKGROUND, ADDRESSES, CONFIRM_LOCAL, EXTERNAL, INTERNAL, DONE
}

internal enum class HttpSecurity { MOST_SECURE, LESS_SECURE }

/** Draft state survives rotation and theme changes, never process death. No credentials in saved state. */
internal class SetupState : ViewModel() {
    var step: Step? = null
        private set
    var changed: (() -> Unit)? = null
    var mode: DisplayMode? = null
    var saved: Configuration? = null
    var networkEdit = false
    var locationEdit = false
    var shareLocation = false
    var pairing = false
    var reauth = false
    // Only renewing a working pre-registration profile can keep its original access.
    val legacySignIn get() = reauth && saved != null && saved?.installId == null &&
        saved?.dashboard?.origin == site?.origin
    var manual = ""
    var nameInitialized = false
        private set
    var name = Build.MODEL.orEmpty().take(60)
        set(value) {
            field = value
            nameInitialized = true
        }
    var denied = false
    var directEntry = false
    var external: ExternalDraft? = null
    var editHomeNetwork = false
    var fromManual = false
    var site: Dashboard? = null
    var grant: Grant? = null
    var authOrigin: String? = null
    var installId: String? = null
    var dashboardOnly = false
    var reports = true
    var remote: String? = null
    var homeRule: String? = null
    var internalText = ""
    var localCandidate: Dashboard? = null
    val editingAddresses get() = networkEdit && saved?.canEditInternal == true
    var auto = false
    var networkWarning = false
    var wifiName: String? = null
    var setupNetwork: Network? = null
    var security: HttpSecurity? = null
    var failure = Problem.SERVER
    var retry = Step.LOGIN
    var managedChoices: Set<ManagedGrant>? = null
    var messages = true
    var automaticUpdates = true
    var result: Configuration? = null
    private var job: Job? = null

    fun start(existing: Configuration?, networkOnly: Boolean = false, signInAgain: Boolean = false,
        locationOnly: Boolean = false, kiosk: Boolean = com.smartqasa.view.Product.kiosk) {
        clear()
        mode = existing?.display ?: DisplayMode(kiosk = kiosk)
        if (existing != null) reports = existing.reports
        saved = existing
        networkEdit = networkOnly
        locationEdit = locationOnly
        shareLocation = (networkOnly || signInAgain || locationOnly) && existing?.shareLocation == true
        reauth = signInAgain
        site = existing?.dashboard
        remote = existing?.remote
        if (editingAddresses) {
            homeRule = existing?.network?.takeIf(HomeNetwork::trusted)
            internalText = existing?.internalOrigin.orEmpty()
        }
        if (networkOnly && existing?.dashboard?.usesHttp == true) {
            security = when {
                existing.network == HomeNetwork.LESS_SECURE -> HttpSecurity.LESS_SECURE
                HomeNetwork.trusted(existing.network) -> HttpSecurity.MOST_SECURE
                else -> null
            }
        }
        manual = existing?.dashboard?.url.orEmpty()
        go(when {
            locationOnly -> Step.LOCATION
            networkOnly && site?.usesHttp == true -> Step.SECURITY
            editingAddresses -> Step.ADDRESSES
            networkOnly && remote != null -> Step.LINK
            networkOnly -> Step.NETWORK
            signInAgain -> Step.LOGIN
            else -> Step.WELCOME
        })
    }

    fun clear() {
        job?.cancel()
        job = null
        step = null
        saved = null
        result = null
        managedChoices = null
        messages = true
        automaticUpdates = true
        localCandidate = null
        homeRule = null
        internalText = ""
        site = null
        pairing = false
        grant = null
        authOrigin = null
        installId = null
        dashboardOnly = false
        reports = true
        shareLocation = false
        locationEdit = false
        wifiName = null
        remote = null
        manual = ""
        nameInitialized = false
        denied = false
        directEntry = false
        external = null
        editHomeNetwork = false
        fromManual = false
        networkWarning = false
        setupNetwork = null
        security = null
        auto = false
    }

    fun pair(existing: Configuration) {
        clear()
        saved = existing
        site = existing.dashboard
        mode = existing.display
        reports = existing.reports
        pairing = true
        reauth = false
        networkEdit = false
        go(Step.NAME)
    }

    fun registered(registration: Registration, finish: (String?, String?) -> Unit) {
        val home = checkNotNull(site)
        check(!networkEdit && grant != null && registration.installId.isNotBlank())
        dashboardOnly = false
        installId = registration.installId
        setupNetwork = null
        if (reauth) return finish(saved?.network, saved?.remote)
        remote = linkOrigin(registration.remote)?.takeIf { home.local && it != home.origin }
        // The phone shows the Link and its selected switch before the user continues.
        auto = !Product.kiosk && mode?.kiosk == false && remote != null
        go(if (home.local) Step.LOCAL else Step.LOCATION)
    }

    fun afterLocation(enabled: Boolean, finish: (String?, String?) -> Unit) {
        shareLocation = enabled
        when {
            locationEdit -> {
                result = checkNotNull(saved).copy(shareLocation = enabled)
                go(Step.DONE)
            }
            site?.usesHttp == true -> go(Step.SECURITY)
            auto && remote != null && mode?.kiosk == false && !Product.kiosk -> go(Step.NETWORK)
            else -> finish(null, remote.takeIf { auto })
        }
    }

    fun go(next: Step) {
        job?.cancel()
        job = null
        if (next == Step.ADDRESSES) localCandidate = null
        step = next
        changed?.invoke()
    }

    fun fail(reason: Problem, retryAt: Step = Step.LOGIN) {
        failure = reason
        retry = retryAt
        go(Step.ERROR)
    }

    fun <T> run(retryAt: Step, work: suspend () -> T, done: (T) -> Unit) {
        retry = retryAt
        go(Step.CHECKING)
        job = viewModelScope.launch {
            try {
                val value = withContext(Dispatchers.IO) { work() }
                job = null
                done(value)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                fail(e.asProblem(), retryAt)
            }
        }
    }
}
