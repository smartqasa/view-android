package com.smartqasa.view.assist

import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.smartqasa.view.Configuration
import com.smartqasa.view.R
import com.smartqasa.view.connection.HomeRoutes
import com.smartqasa.view.connection.Session
import com.smartqasa.view.kiosk.DeviceSettings
import com.smartqasa.view.kiosk.inControls
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

internal fun DeviceSettings.assistRows(host: AppCompatActivity, home: Configuration,
    routes: HomeRoutes, current: () -> Boolean) {
    val options = AssistOptions.read(host, home)
    fun save(updated: AssistOptions) {
        if (!isShowing || !current()) return
        updated.save(host, home)
        refresh()
    }
    row(R.string.assist_preferred, options.pipeline?.name ?: host.getString(R.string.assist_default),
        R.id.assistPipeline, R.string.assist_preferred_detail) {
        host.choosePipeline(home, routes, options.pipeline, { isShowing && current() }) {
            save(options.copy(pipeline = it))
        }
    }
    val modes = arrayOf(host.getString(R.string.talk), host.getString(R.string.assist_keyboard))
    val selected = if (options.typeFirst) 1 else 0
    row(R.string.assist_input, modes[selected], R.id.assistInput, R.string.assist_input_detail) {
        MaterialAlertDialogBuilder(host).setTitle(R.string.assist_input)
            .setSingleChoiceItems(modes, selected) { dialog, which ->
                save(options.copy(typeFirst = which == 1))
                dialog.dismiss()
            }.setNegativeButton(android.R.string.cancel, null).show().inControls(host)
    }
    toggleRow(R.string.assist_spoken, options.speak, R.id.assistSpoken, R.string.assist_spoken_detail) {
        save(options.copy(speak = !options.speak))
    }
    if (home.registered) toggleRow(R.string.assist_area, options.area, R.id.assistArea, R.string.assist_area_detail) {
        save(options.copy(area = !options.area))
    }
}

private fun AppCompatActivity.choosePipeline(home: Configuration, routes: HomeRoutes,
    selected: Pipeline.Choice?, current: () -> Boolean, choose: (Pipeline.Choice?) -> Unit) {
    var request: Job? = null
    val loading = MaterialAlertDialogBuilder(this).setTitle(R.string.assist_preferred)
        .setMessage(R.string.assist_loading).setNegativeButton(android.R.string.cancel, null)
        .show().inControls(this) { request?.cancel() }
    request = lifecycleScope.launch {
        val result = try {
            withTimeoutOrNull(15_000) {
                val site = routes.resolve(home) ?: return@withTimeoutOrNull null
                Session(routes, home, site).connected { Pipeline.list(it) }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) { null }
        if (!loading.isShowing) return@launch
        loading.dismiss()
        if (!current() || !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return@launch
        val choices = result?.let(Pipeline::choices).orEmpty()
        // The default remains available even if a saved pipeline disappeared or the home is offline.
        if (choices.isEmpty()) {
            MaterialAlertDialogBuilder(this@choosePipeline).setTitle(R.string.assist_preferred)
                .setMessage(R.string.assist_list_failed)
                .setPositiveButton(R.string.assist_default) { _, _ -> choose(null) }
                .setNegativeButton(android.R.string.cancel, null).show().inControls(this@choosePipeline)
            return@launch
        }
        val names = listOf(getString(R.string.assist_default)) + choices.map { it.name }
        val checked = if (selected == null) 0 else names.indices.firstOrNull {
            it > 0 && choices[it - 1].id == selected.id
        } ?: -1
        MaterialAlertDialogBuilder(this@choosePipeline).setTitle(R.string.assist_preferred)
            .setSingleChoiceItems(names.toTypedArray(), checked) { dialog, index ->
                choose(choices.getOrNull(index - 1))
                dialog.dismiss()
            }.setNegativeButton(android.R.string.cancel, null).show().inControls(this@choosePipeline)
    }
}
