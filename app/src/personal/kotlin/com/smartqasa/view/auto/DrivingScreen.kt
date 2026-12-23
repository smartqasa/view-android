package com.smartqasa.view.auto

import android.os.SystemClock
import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.ScreenManager
import androidx.car.app.constraints.ConstraintManager
import androidx.car.app.model.Template
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.coroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

private const val CHANGED = "Controls changed. Refresh and try again."

/** Only the visible session polls. All pages share one signed snapshot and one command in flight. */
private class DrivingState(private val context: CarContext, private val lifecycle: Lifecycle) : DefaultLifecycleObserver {
    private val client = AutoClient(context)
    private val screens = context.getCarService(ScreenManager::class.java)
    private val limits = context.getCarService(ConstraintManager::class.java)
    val templates = CarTemplates(context, context.carAppApiLevel,
        limits.getContentLimit(ConstraintManager.CONTENT_LIMIT_TYPE_LIST),
        limits.getContentLimit(ConstraintManager.CONTENT_LIMIT_TYPE_GRID))
    private var request: Job? = null
    private var active = false
    private var refreshing = false
    private var nextTap = 0L
    private var layout: AutoLayout? = null
    var error: String? = null
        private set
    var pending: CarTarget? = null
        private set
    var selected = 0
    // Reject queued clicks from a previous session or from before an accepted action.
    var generation = 0
        private set

    init { lifecycle.addObserver(this) }
    override fun onStart(owner: LifecycleOwner) {
        active = true
        refresh()
    }
    override fun onStop(owner: LifecycleOwner) {
        active = false
        generation++
        request?.cancel()
        layout = null
        error = null
        pending = null
        refreshing = false
    }

    fun current(): AutoLayout? {
        if (layout != null && !client.canDisplay()) {
            generation++
            layout = null
            error = CHANGED
        }
        return layout
    }

    fun matches(snapshot: AutoLayout, target: CarTarget): Boolean {
        val latest = current() ?: return false
        return active && pending == null && latest.revision == snapshot.revision &&
            target.find(latest) == target.find(snapshot) && target.find(latest)?.actionable == true
    }

    private fun toast(message: String) = CarToast.makeText(context, message, CarToast.LENGTH_SHORT).show()

    fun execute(snapshot: AutoLayout, target: CarTarget, confirmed: Boolean) {
        if (pending != null || SystemClock.elapsedRealtime() < nextTap) return
        if (!matches(snapshot, target)) {
            toast(CHANGED)
            screens.top.invalidate()
            return
        }
        val latest = layout ?: return
        request?.cancel()
        nextTap = SystemClock.elapsedRealtime() + 1_500L
        generation++
        pending = target
        screens.top.invalidate()
        request = lifecycle.coroutineScope.launch {
            try {
                client.tap(latest, target.tab, target.item, confirmed)
                toast("Action sent")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                toast((e as? AutoFailure)?.message ?: "Action unconfirmed. Check the current state.")
            }
            currentCoroutineContext().ensureActive()
            // Fetch after any outcome, including lost acknowledgments. Never repeat the command.
            poll()
        }
    }

    fun refresh() {
        if (!active || pending != null || refreshing) return
        request?.cancel()
        request = lifecycle.coroutineScope.launch { poll() }
    }

    private suspend fun poll() {
        while (currentCoroutineContext().isActive) {
            refreshing = true
            val previous = layout
            val before = error
            val sending = pending != null
            try {
                val result = client.load()
                currentCoroutineContext().ensureActive()
                layout = result
                error = null
                if (previous?.revision != result.revision) selected = 0
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                layout = null
                error = (e as? AutoFailure)?.message ?: "Could not load controls."
            }
            refreshing = false
            pending = null
            if (previous != layout || before != error || sending) screens.top.invalidate()
            if (layout == null || layout?.tabs?.isEmpty() == true) return
            // Recheck local consent more often than opening a connection to the home.
            repeat(4) {
                delay(5_000)
                if (current() == null) {
                    screens.top.invalidate()
                    return
                }
            }
        }
    }
}

internal class DrivingScreen private constructor(
    context: CarContext, private val state: DrivingState, private val page: CarPage,
) : Screen(context) {
    constructor(context: CarContext, lifecycle: Lifecycle) : this(context, DrivingState(context, lifecycle), CarPage())

    override fun onGetTemplate(): Template {
        val templates = state.templates
        val back = page != CarPage()
        val snapshot = state.current()
        val generation = state.generation
        fun top() = generation == state.generation && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) &&
            screenManager.top === this
        if (snapshot == null) return state.error?.let { message ->
            templates.notice(message, back) { if (top()) state.refresh() }
        } ?: templates.loading(back)
        if (snapshot.tabs.isEmpty()) return templates.notice(
            "When parked, set up Android Auto for this phone in SmartQasa View in Home Assistant.", back,
        ) { if (top()) state.refresh() }
        return templates.browse(snapshot, page, state.selected, state.pending, select = { index ->
            if (top() && state.current()?.revision == snapshot.revision && state.selected != index) {
                state.selected = index
                invalidate()
            }
        }, navigate = { next ->
            if (top() && state.current()?.revision == snapshot.revision)
                screenManager.push(DrivingScreen(carContext, state, next))
        }, tap = { target ->
            if (top() && (page.group ?: state.selected) == target.tab) {
                if (target.find(snapshot)?.confirm == true) {
                    if (state.matches(snapshot, target))
                        screenManager.push(ConfirmScreen(carContext, state, snapshot, target))
                    else invalidate()
                } else state.execute(snapshot, target, confirmed = false)
            }
        })
    }
}

private class ConfirmScreen(
    context: CarContext, private val state: DrivingState, private val snapshot: AutoLayout, private val target: CarTarget,
) : Screen(context) {
    private val generation = state.generation
    private var closed = false

    private fun choose(confirm: Boolean) {
        if (closed || screenManager.top !== this || !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return
        closed = true
        finish()
        if (confirm && generation == state.generation) state.execute(snapshot, target, confirmed = true)
    }

    override fun onGetTemplate(): Template {
        val item = target.find(snapshot)
        if (item == null || generation != state.generation || !state.matches(snapshot, target))
            return state.templates.notice(CHANGED, true)
        return state.templates.confirmation(item, { choose(false) }, { choose(true) })
    }
}
