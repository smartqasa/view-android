package com.smartqasa.view

import android.Manifest
import android.app.ActivityManager
import android.os.Build
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isEmpty
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.core.DisplayMode
import com.smartqasa.view.core.NearbyHome
import com.smartqasa.view.databinding.ActivitySettingsBinding
import com.smartqasa.view.discovery.HomeSearch
import com.smartqasa.view.discovery.canReachLocalHomes

class SetupForm(private val activity: AppCompatActivity, private val onSave: (Configuration) -> Unit) {
    private lateinit var ui: ActivitySettingsBinding
    private val store by lazy { SettingsStore(activity) }
    private var search: HomeSearch? = null
    var pendingSearch = false
    private val permission = activity.registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (!::ui.isInitialized || !ui.root.isAttachedToWindow) return@registerForActivityResult
        when {
            !granted -> showStatus(R.string.permission_help, R.color.warning)
            pendingSearch -> findHomes()
            else -> submit()
        }
    }

    fun show() {
        ui = ActivitySettingsBinding.inflate(activity.layoutInflater)
        activity.fitScreen(ui.root)
        val saved = store.read()
        val display = saved?.display ?: DisplayMode()
        with(ui) {
            if (saved != null) {
                heading.setText(R.string.settings)
                address.setText(saved.dashboard.url)
                open.setText(R.string.save_changes)
                clear.isVisible = true
            }
            address.doAfterTextChanged { addressLayout.error = null }
            modes.addOnButtonCheckedListener { _, id, checked ->
                if (checked) {
                    displayOptions.isVisible = id == R.id.kiosk
                    modeInfo.setText(if (id == R.id.kiosk) R.string.kiosk_info else R.string.phone_info)
                }
            }
            modes.check(if (display.kiosk) R.id.kiosk else R.id.phone)
            keepAwake.isChecked = display.keepAwake
            brightness.value = display.brightness.toFloat()
            brightnessValue.text = brightnessLabel(brightness.value)
            brightness.setLabelFormatter(::brightnessLabel)
            brightness.addOnChangeListener { _, value, _ -> brightnessValue.text = brightnessLabel(value) }

            help.setOnClickListener { activity.signInHelp(kiosk = false) }
            search.setOnClickListener { if (localAccess(forSearch = true)) findHomes() }
            open.setOnClickListener { submit() }
            clear.setOnClickListener { confirmReset() }
        }
    }

    private fun brightnessLabel(value: Float) = if (value == 0f) activity.getString(R.string.follow_system)
        else activity.getString(R.string.percent, value.toInt())

    private fun localAccess(forSearch: Boolean): Boolean {
        if (Build.VERSION.SDK_INT < 37 || activity.canReachLocalHomes()) return true
        pendingSearch = forSearch
        permission.launch(Manifest.permission.ACCESS_LOCAL_NETWORK)
        return false
    }

    private fun findHomes() {
        ui.homes.removeAllViews()
        showStatus(R.string.searching)
        ui.search.isEnabled = false
        val session = HomeSearch(activity, ::showHomes) { failed ->
            search = null
            ui.search.isEnabled = true
            ui.search.setText(R.string.find_again)
            if (ui.homes.isEmpty()) {
                if (failed) showStatus(R.string.discovery_failed, R.color.error)
                else showStatus(R.string.no_homes)
            }
        }
        search = session
        session.start()
    }

    private fun showStatus(message: Int, color: Int = R.color.secondary_text) {
        ui.searchStatus.setText(message)
        ui.searchStatus.setTextColor(activity.getColor(color))
    }

    internal fun showHomes(homes: List<NearbyHome>) {
        ui.homes.removeAllViews()
        showStatus(if (homes.isEmpty()) R.string.searching else R.string.choose_home)
        homes.forEach { candidate ->
            ui.homes.addView(MaterialButton(activity).apply {
                text = activity.getString(R.string.home_result, candidate.name, candidate.address)
                isAllCaps = false
                setOnClickListener {
                    stopSearch()
                    ui.address.setText(candidate.address)
                    ui.address.setSelection(candidate.address.length)
                    ui.homes.removeAllViews()
                    showStatus(R.string.verify_address)
                    ui.open.requestFocus()
                }
            })
        }
    }

    private fun stopSearch() {
        search?.stop()
        search = null
        ui.search.isEnabled = true
        ui.search.setText(R.string.find_again)
    }

    fun stop() {
        if (search != null) {
            stopSearch()
            ui.homes.removeAllViews()
            showStatus(R.string.nearby_intro)
        }
    }

    private fun submit() {
        val home = Dashboard.forSetup(ui.address.text.toString())
        if (home == null) {
            ui.addressLayout.error = activity.getString(R.string.address_error)
            ui.address.requestFocus()
            return
        }
        if (home.local && !localAccess(forSearch = false)) return
        val display = DisplayMode(ui.kiosk.isChecked, ui.keepAwake.isChecked, ui.brightness.value.toInt())
        val config = Configuration(home, display)
        if (home.usesHttp && home.origin != store.read()?.dashboard?.origin) {
            MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.http_title)
                .setMessage(activity.getString(R.string.http_warning, home.origin))
                .setPositiveButton(R.string.http_accept) { _, _ -> save(config) }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        } else save(config)
    }

    private fun save(config: Configuration) {
        store.save(config)
        onSave(config)
    }

    private fun confirmReset() {
        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.clear_title)
            .setMessage(R.string.clear_message)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.clear_data) { _, _ ->
                val cleared = runCatching { activity.getSystemService(ActivityManager::class.java).clearApplicationUserData() }
                if (cleared.getOrDefault(false).not()) {
                    Toast.makeText(activity, R.string.clear_failed, Toast.LENGTH_LONG).show()
                }
            }.show()
    }
}
