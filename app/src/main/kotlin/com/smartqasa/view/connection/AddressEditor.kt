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
    val primary = saved.primaryExternal
    var cloud = if (saved.cloud) saved.remote ?: primary else linkOrigin(primary)
    var useCloud = saved.cloud
    var manual = if (saved.cloud) saved.previousExternal.orEmpty() else (saved.remote ?: primary).orEmpty()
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

    fun external() = Page(activity, R.string.external_title, back).apply {
        val automatic = HomeNetwork.trusted(saved.network) && (saved.dashboard.local || saved.internalOrigin != null)
        switchOption(R.id.useCloud, R.string.external_switch, edit.useCloud)
            .setOnCheckedChangeListener { _, checked ->
                if (draft.external !== edit || draft.step != Step.EXTERNAL) return@setOnCheckedChangeListener
                if (checked && edit.cloud == null) discover() else {
                    edit.useCloud = checked
                    edit.failed = false
                    draft.go(Step.EXTERNAL)
                }
            }
        if (edit.useCloud) {
            val cloud = checkNotNull(edit.cloud)
            if (!saved.cloud || cloud != (saved.remote ?: edit.primary)) {
                if (linkOrigin(cloud) == null && cloud != (saved.remote ?: edit.primary)) copy(cloud)
                action(R.id.saveAddress, R.string.save_changes, true) {
                    apply(Step.EXTERNAL) { saved.forRemoteAddress(cloud, automatic && edit.always, cloud = true) }
                }
            }
            return@apply
        }
        if (edit.failed) copy(text(R.string.external_missing), R.color.warning)
        else copy(text(if (automatic) R.string.external_hint else R.string.external_only_hint))
        val field = input(R.id.remoteAddress, R.string.external_title, edit.manual, true) { edit.manual = it }
        if (automatic) switchOption(R.id.alwaysLink, R.string.use_link, edit.always)
            .setOnCheckedChangeListener { _, checked -> edit.always = checked }
        action(R.id.saveAddress, R.string.save_changes, true) {
            val url = externalOrigin(edit.manual)
            if (url == null || url == saved.internalOrigin || saved.dashboard.local && url == saved.dashboard.origin) {
                field.error = text(R.string.external_invalid)
                field.editText?.requestFocus()
                return@action
            }
            val always = automatic && edit.always
            apply(Step.EXTERNAL) { saved.forRemoteAddress(url, always) }
        }
        if (edit.failed) {
            link(R.id.refreshLink, R.string.lookup_link, ::discover)
        }
        if (saved.remote != null) {
            link(R.id.removeRemote, if (edit.primary == null) R.string.external_remove else R.string.external_reset) {
                apply(Step.EXTERNAL) { saved.forRemoteAddress(null, false) }
            }
        }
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

    fun internalAddress(requestLocal: () -> Unit) = Page(activity, R.string.internal_url, back).apply {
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
        val home = saved.copy(network = rule)
        if (home.canFindInternal) {
            action(R.id.internalAddress, R.string.find_internal) {
                if (!current() || draft.step != Step.INTERNAL) return@action
                draft.run(Step.INTERNAL, { home.internalAddress(routes) }) {
                    if (!current()) return@run draft.fail(Problem.NETWORK, Step.INTERNAL)
                    draft.internalText = it.origin
                    draft.localCandidate = it
                    draft.go(Step.CONFIRM_LOCAL)
                }
            }
        }
        if (saved.internalOrigin != null) {
            link(R.id.removeInternal, if (saved.dashboard.local) R.string.external_reset else R.string.remove_internal) {
                apply(Step.INTERNAL) {
                    if (saved.dashboard.local) saved.forLocalAddress(saved.dashboard)
                    else saved.forInternalAddress(null)
                }
            }
        }
    }
}
