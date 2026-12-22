package com.smartqasa.view.connection

import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import com.smartqasa.view.Configuration
import com.smartqasa.view.R
import com.smartqasa.view.SettingsStore
import com.smartqasa.view.browser.Problem
import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.core.HomeNetwork
import com.smartqasa.view.core.linkOrigin
import com.smartqasa.view.discovery.canReachLocalHomes

/** Edits stay local to this screen until Save, including any Link found by network/url. */
internal class ExternalDraft(saved: Configuration) {
    val primary = saved.dashboard.takeUnless { it.local }?.origin
    var cloud = linkOrigin(saved.remote) ?: linkOrigin(primary)
    var useCloud = cloud != null && (saved.remote ?: primary) == cloud
    var manual = saved.remote?.takeIf { linkOrigin(it) == null } ?: saved.previousExternal
        ?: primary?.takeIf { linkOrigin(it) == null }.orEmpty()
    var failed = false
    var always = saved.alwaysRemote
}

internal class AddressEditor(
    private val activity: AppCompatActivity,
    private val draft: SetupState,
    private val routes: HomeRoutes,
    private val back: () -> Unit,
) {
    private val saved = checkNotNull(draft.saved)
    private val edit = checkNotNull(draft.external)
    private val store = SettingsStore(routes.app)

    init { check(saved.canEditServer) }

    private fun text(label: Int) = activity.getString(label)
    private fun current() = draft.external === edit && store.read()?.sameDelivery(saved) == true
    private fun apply(step: Step, change: () -> Configuration) {
        if (draft.external !== edit || draft.step != step) return
        if (!current()) return draft.fail(Problem.NETWORK, step)
        draft.run(step, { change() }) { updated ->
            if (!current()) return@run draft.fail(Problem.NETWORK, step)
            draft.result = updated
            draft.go(Step.DONE)
        }
    }

    private fun discover() {
        if (draft.external !== edit || draft.step != Step.EXTERNAL) return
        draft.run(Step.EXTERNAL, { saved.findHomeLink(routes) }) { origin ->
            if (!current()) return@run draft.fail(Problem.NETWORK, Step.EXTERNAL)
            edit.failed = origin == null
            if (origin != null) {
                edit.cloud = origin
                edit.useCloud = true
            }
            draft.go(Step.EXTERNAL)
        }
    }

    fun external() = Page(activity, R.string.external_title).apply {
        val automatic = HomeNetwork.trusted(saved.network) && (saved.dashboard.local || saved.internalOrigin != null)
        copy(text(if (automatic) R.string.external_hint else R.string.external_only_hint))
        checkOption(R.id.useCloud, text(R.string.external_switch), edit.useCloud)
            .setOnCheckedChangeListener { _, checked ->
                if (draft.external !== edit || draft.step != Step.EXTERNAL) return@setOnCheckedChangeListener
                if (checked && edit.cloud == null) discover() else {
                    edit.useCloud = checked
                    edit.failed = false
                    draft.go(Step.EXTERNAL)
                }
            }
        if (edit.failed) copy(text(R.string.external_missing), R.color.warning)
        if (edit.useCloud) copy(checkNotNull(edit.cloud)) else copy(text(R.string.external_manual))
        val field = if (edit.useCloud) null else
            input(R.id.remoteAddress, R.string.external_title, edit.manual, true) { edit.manual = it }
        if (automatic) checkOption(R.id.alwaysLink, text(R.string.use_link), edit.always)
            .setOnCheckedChangeListener { _, checked -> edit.always = checked }
        action(R.id.saveAddress, R.string.save_changes, true) {
            val url = if (edit.useCloud) edit.cloud else externalOrigin(edit.manual)
            if (url == null || url == saved.internalOrigin) {
                field?.error = text(R.string.external_invalid)
                field?.editText?.requestFocus()
                return@action
            }
            val always = automatic && edit.always
            val origin = url.takeUnless { it == edit.primary && !always }
            apply(Step.EXTERNAL) { saved.forRemoteAddress(origin, always) }
        }
        if (edit.useCloud || edit.failed) {
            link(R.id.refreshLink, R.string.lookup_link, ::discover)
        }
        if (saved.remote != null) {
            link(R.id.removeRemote, if (edit.primary == null) R.string.external_remove else R.string.external_reset) {
                apply(Step.EXTERNAL) { saved.forRemoteAddress(null, false) }
            }
        }
        link(R.id.back, R.string.go_back, back)
    }

    fun localPermissionResult(granted: Boolean) {
        val candidate = draft.localCandidate ?: return
        draft.localCandidate = null
        if (!granted || !activity.canReachLocalHomes()) return draft.fail(Problem.PERMISSION, Step.INTERNAL)
        if (saved.localReplacement(draft.internalText)?.url != candidate.url) return
        saveInternal(candidate)
    }

    private fun saveInternal(candidate: Dashboard) {
        val rule = draft.homeRule?.takeIf(HomeNetwork::trusted) ?: return
        apply(Step.INTERNAL) { saved.copy(network = rule).forLocalAddress(candidate) }
    }

    fun internalAddress(requestLocal: () -> Unit) = Page(activity, R.string.internal_url).apply {
        val rule = draft.homeRule
        copy(text(R.string.external_local_hint))
        val caution = copy(text(R.string.local_http_detail), R.color.warning)
        val field = input(R.id.internalUrl, R.string.internal_url, draft.internalText, true) {
            draft.internalText = it
            caution.isVisible = it.trim().startsWith("http://", true)
        }
        caution.isVisible = draft.internalText.trim().startsWith("http://", true)
        if (rule == null) copy(text(R.string.local_address_rule))
        action(R.id.saveAddress, if (rule == null) R.string.choose_home_network else R.string.save_changes, true) {
            if (draft.external !== edit || draft.step != Step.INTERNAL) return@action
            val candidate = saved.localReplacement(draft.internalText)
            if (candidate == null) {
                field.error = text(R.string.invalid_internal)
                field.editText?.requestFocus()
                return@action
            }
            if (rule == null) {
                draft.networkWarning = false
                draft.go(Step.NETWORK)
            } else if (candidate.local && !activity.canReachLocalHomes()) {
                draft.localCandidate = candidate
                requestLocal()
            } else saveInternal(candidate)
        }
        if (saved.internalOrigin != null) {
            link(R.id.removeInternal, if (saved.dashboard.local) R.string.external_reset else R.string.remove_internal) {
                apply(Step.INTERNAL) {
                    if (saved.dashboard.local) saved.forLocalAddress(saved.dashboard)
                    else saved.forInternalAddress(null)
                }
            }
        }
        link(R.id.back, R.string.go_back, back)
    }
}
