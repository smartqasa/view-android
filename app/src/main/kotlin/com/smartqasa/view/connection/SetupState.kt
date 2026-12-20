package com.smartqasa.view.connection

import android.net.Network
import android.os.Build
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.smartqasa.view.Configuration
import com.smartqasa.view.browser.Problem
import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.core.DisplayMode
import com.smartqasa.view.core.HomeNetwork
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal enum class Step {
    MODE, WELCOME, SEARCH, MANUAL, LOGIN, CHECKING, ERROR, NAME, UNAVAILABLE, LOCAL, SECURITY, LINK, NETWORK,
    CONFIRM_LOCAL, DONE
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
    var reauth = false
    // Only renewing a working pre-registration profile can keep its original access.
    val legacySignIn get() = reauth && saved != null && saved?.webhook == null &&
        saved?.dashboard?.origin == site?.origin
    var manual = ""
    var name = Build.MODEL.orEmpty().take(60)
    var denied = false
    var directEntry = false
    var fromManual = false
    var site: Dashboard? = null
    var grant: Grant? = null
    var authOrigin: String? = null
    var webhook: String? = null
    var reports = true
    var remote: String? = null
    var localCandidate: Dashboard? = null
    var auto = false
    var networkWarning = false
    var setupNetwork: Network? = null
    var security: HttpSecurity? = null
    var failure = Problem.SERVER
    var retry = Step.LOGIN
    var result: Configuration? = null
    private var job: Job? = null

    fun start(existing: Configuration?, networkOnly: Boolean = false, signInAgain: Boolean = false) {
        clear()
        mode = existing?.display
        if (existing?.webhook != null) reports = existing.reports
        saved = existing
        networkEdit = networkOnly
        reauth = signInAgain
        site = existing?.dashboard
        remote = existing?.remote
        if (networkOnly && existing?.dashboard?.usesHttp == true) {
            security = when {
                existing.network == HomeNetwork.LESS_SECURE -> HttpSecurity.LESS_SECURE
                HomeNetwork.trusted(existing.network) -> HttpSecurity.MOST_SECURE
                else -> null
            }
        }
        manual = existing?.dashboard?.url.orEmpty()
        go(when {
            networkOnly && site?.usesHttp == true -> Step.SECURITY
            networkOnly && remote != null -> Step.LINK
            networkOnly -> Step.NETWORK
            signInAgain -> Step.LOGIN
            existing != null -> Step.WELCOME
            else -> Step.MODE
        })
    }

    fun clear() {
        job?.cancel()
        job = null
        step = null
        saved = null
        result = null
        localCandidate = null
        site = null
        grant = null
        authOrigin = null
        webhook = null
        reports = true
        remote = null
        manual = ""
        denied = false
        directEntry = false
        fromManual = false
        networkWarning = false
        setupNetwork = null
        security = null
        auto = false
    }

    fun registered(registration: Registration, finish: (String?, String?) -> Unit) {
        val home = checkNotNull(site)
        check(!networkEdit && grant != null && registration.webhook.isNotBlank())
        webhook = registration.webhook
        setupNetwork = null
        if (reauth) return finish(saved?.network, saved?.remote)
        remote = registration.remote?.takeIf { it != home.origin }
        when {
            home.usesHttp -> go(Step.SECURITY)
            remote != null -> go(Step.LINK)
            home.local -> go(Step.LOCAL)
            else -> finish(null, null)
        }
    }

    fun go(next: Step) {
        job?.cancel()
        job = null
        if (next == Step.LINK) localCandidate = null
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
