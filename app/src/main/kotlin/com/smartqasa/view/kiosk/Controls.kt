package com.smartqasa.view.kiosk

import android.Manifest
import android.app.Dialog
import android.app.WallpaperManager
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.net.Uri
import android.provider.Settings
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.edit
import androidx.core.util.Consumer
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.smartqasa.view.databinding.NotificationOfferBinding
import com.smartqasa.view.Configuration
import com.smartqasa.view.ManagedGrant
import com.smartqasa.view.PhoneSensorChoices
import com.smartqasa.view.assist.assistRows
import com.smartqasa.view.ExtraPhoneSensors
import com.smartqasa.view.core.HomeNetwork
import com.smartqasa.view.connection.HomeRoutes
import com.smartqasa.view.connection.RegistrationLabels
import com.smartqasa.view.discovery.canReachLocalHomes
import com.smartqasa.view.SetupForm
import com.smartqasa.view.showPrivacyPolicy
import com.smartqasa.view.signInHelp
import com.smartqasa.view.R
import com.smartqasa.view.mobile.AlertOptions
import com.smartqasa.view.mobile.AlertService
import com.smartqasa.view.mobile.Delivery
import com.smartqasa.view.mobile.SensorFrequency
import com.smartqasa.view.mobile.SensorPlan
import com.smartqasa.view.mobile.LocationSharing
import com.smartqasa.view.mobile.ManagedDevice
import com.smartqasa.view.mobile.Outcome
import com.smartqasa.view.Product
import com.smartqasa.view.personalSecurityRows
import com.smartqasa.view.updates.Distribution
import kotlin.math.roundToInt

/** Nested settings and PIN dialogs must never outlive the current controls session. */
internal fun <T : Dialog> T.inControls(host: AppCompatActivity, onClose: () -> Unit = {}): T {
    val lifecycle = host.lifecycle
    val detach = host.kioskDrawer?.trackPrompt(this)
    // A single-task launcher can receive Home without ever reaching onStop.
    // Close open value editors and confirmations along with the authorized drawer.
    val onHome = Consumer<Intent> {
        if (it.action == Intent.ACTION_MAIN && it.hasCategory(Intent.CATEGORY_HOME)) dismiss()
    }
    val observer = object : DefaultLifecycleObserver {
        override fun onStop(owner: LifecycleOwner) { dismiss() }
    }
    setOnDismissListener {
        detach?.invoke()
        lifecycle.removeObserver(observer)
        host.removeOnNewIntentListener(onHome)
        onClose()
    }
    host.addOnNewIntentListener(onHome)
    lifecycle.addObserver(observer)
    return this
}

internal fun AppCompatActivity.note(label: Int) = Toast.makeText(this, label, Toast.LENGTH_LONG).show()

private fun messageDetail(saved: Configuration) =
    if (saved.foregroundTextOnly) R.string.local_notifications else R.string.alerts_allow

internal fun AppCompatActivity.notificationOffer(saved: Configuration, allow: () -> Unit) {
    if (!AlertOptions(this).takeOffer(saved)) return
    val sheet = BottomSheetDialog(this)
    val ui = NotificationOfferBinding.inflate(layoutInflater)
    ui.notificationDetail.setText(messageDetail(saved))
    ui.allowNotifications.setOnClickListener { sheet.dismiss(); allow() }
    ui.skipNotifications.setOnClickListener { sheet.dismiss() }
    sheet.setContentView(ui.root)
    sheet.show()
    sheet.inControls(this)
}

internal fun AppCompatActivity.confirm(title: Int, message: Int, yes: Int, action: () -> Unit) {
    val session = kioskDrawer
    MaterialAlertDialogBuilder(this).setTitle(title).setMessage(message)
        .setNegativeButton(R.string.go_back, null).setPositiveButton(yes) { _, _ ->
            if (session == null || session === kioskDrawer) action()
        }.show().inControls(this)
}

internal fun AppCompatActivity.menu(title: Int, items: List<Pair<String, () -> Unit>>) {
    MaterialAlertDialogBuilder(this).setTitle(title)
        .setItems(items.map { it.first }.toTypedArray()) { _, index -> items[index].second() }
        .setNegativeButton(R.string.close, null).show().inControls(this)
}

internal class Controls(
    private val activity: AppCompatActivity,
    private val screen: KioskScreen,
    private val read: () -> Configuration?,
    private val save: (Configuration) -> Unit,
    private val protection: Protection,
    private val homeApp: HomeApp,
    private val maintenance: () -> Unit,
    private val dashboard: () -> Unit,
    private val changeServer: () -> Unit,
    private val connection: (Int?) -> Unit,
    private val serverAddress: (Int) -> Unit,
    private val location: () -> Unit,
    private val register: () -> Unit,
    private val retryRegistration: () -> Unit,
    private val signIn: () -> Unit,
    private val androidSettingsAllowed: ((Boolean) -> Unit) -> Unit,
    private val reload: () -> Unit,
) {
    val levels = Levels(activity)
    val apps = TabletApps(activity, protection)
    private val routes = HomeRoutes(activity, activity.lifecycle)
    private val options = AlertOptions(activity)
    private val extraSensors = ExtraPhoneSensors(activity)
    private val prefs get() = screen.prefs
    private fun label(id: Int) = activity.getString(id)
    private val form = SetupForm(activity)
    private fun confirm(title: Int, text: Int, action: () -> Unit) =
        activity.confirm(title, text, R.string.enable_option, action)
    private data class Pending(val key: String, val registration: String?, val fromSetup: Boolean)
    private var pending: Pending? = null

    private val notices = activity.registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val choice = pending
        pending = null
        val saved = read()
        if (choice?.key == "background_connection" && saved != null && saved.installId == choice.registration) {
            AlertService.sync(activity, saved)
            page?.refresh()
        } else if (granted && choice != null && saved != null && choice.registration == saved.installId) {
            if (choice.key == "initial") AlertService.sync(activity, saved)
            else alerts(saved, choice.key, true, choice.fromSetup)
        }
        else if (choice?.fromSetup == false) activity.note(R.string.notice_unavailable)
    }
    private val permission = activity.registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (read()?.display?.kiosk == true) {
            motion(granted)
            if (!granted) activity.note(R.string.motion_denied)
        }
    }
    private val picture = activity.registerForActivityResult(ActivityResultContracts.GetContent()) {
        if (it != null && read()?.display?.kiosk == true) screen.picture(it)
    }

    private var page: DeviceSettings? = null
    private val review = if (Product.kiosk) PermissionReview(activity, ::openAppPermissions,
        { page?.refresh() }, protection) { screen.hasCamera } else null
    val requestingPermissions get() = review?.requesting == true
    private val locationOptions = LocationOptions(activity, read, ::permissions, { protection.locked }) {
        page?.refresh()
    }
    private val diagnostics = ConnectionSettings(activity, read,
        { protection.locked || protection.lock.pinned }, ::permissions) { home, mode ->
        syncBackgroundConnection(home, mode.persistent)
    }
    private val packages = com.smartqasa.view.apps.PackageControls(activity, protection, read, save, apps) { page }
    private var cameraPrompt: Dialog? = null
    fun close() {
        review?.cancel()
        page?.dismiss()
        page = null
    }
    val showing get() = page?.isShowing == true || cameraPrompt?.isShowing == true
    val settingsFocused get() = !requestingPermissions && cameraPrompt?.isShowing != true && pending == null &&
        page?.takeIf { it.isShowing }?.window?.decorView?.run {
            isAttachedToWindow && isShown && windowVisibility == android.view.View.VISIBLE && hasWindowFocus()
        } == true

    fun refreshSettings() {
        // Refresh the existing page, including its window brightness, without resetting inactivity.
        if (settingsFocused) page?.refresh()
    }

    fun show(category: Int? = null) {
        if (showing) return
        val kiosk = read()?.display?.kiosk ?: return
        page = DeviceSettings(activity, kiosk) {
            val saved = read() ?: return@DeviceSettings
            val mode = saved.display
            val registered = saved.registered
            val route by lazy {
                val site = routes.resolve(saved)
                when {
                    routes.activeNetwork == null -> R.string.route_offline
                    site == null || site.local && !activity.canReachLocalHomes() -> R.string.route_unavailable
                    site.usesHttp -> R.string.route_http
                    else -> R.string.route_https
                }
            }
            val tablet = Product.kiosk && kiosk
            if (tablet) drawerAction(R.string.permission_review, R.drawable.ic_lock, R.id.permissionReview) {
                if (page === this && isShowing) openSetting(R.id.permissionReview)
            }
            drawerAction(if (tablet) R.string.tablet_reload else R.string.reload, R.drawable.ic_refresh, R.id.reload) {
                close()
                reload()
            }
            if (tablet) {
                drawerAction(R.string.play_store, R.drawable.ic_play_store, R.id.playStore) {
                    launchFromDrawer(apps::openPlayStore)
                }
                if (!Product.managed || Build.VERSION.SDK_INT >= Build.VERSION_CODES.R || !protection.locked) {
                    drawerAction(R.string.drawer_android_settings, R.drawable.ic_android_settings, R.id.androidSettings) {
                        launchFromDrawer(apps::openAndroidSettings)
                    }
                }
            }
            drawerAction(if (tablet) R.string.tablet_exit else R.string.exit_view, R.drawable.ic_exit, R.id.exitView,
                if (protection.lock.managed) R.string.exit_protected_summary else 0) { exit(this) }
            group(R.string.home_section)
            if (kiosk != Product.kiosk) {
                val info = if (kiosk) R.string.legacy_display else R.string.legacy_personal
                link(R.string.previous_configuration, info, R.drawable.ic_information, R.id.legacyProfile) {
                    MaterialAlertDialogBuilder(activity).setTitle(R.string.previous_configuration)
                        .setMessage(info).setPositiveButton(R.string.close, null).show().inControls(activity)
                }
            }
            if (!registered && !saved.credential.isNullOrBlank()) {
                link(R.string.register_device, R.string.view_register_hint, R.drawable.ic_server, R.id.registerView) {
                    close()
                    register()
                }
            } else if (registered) {
                when (com.smartqasa.view.SettingsStore(activity).issue(saved.installId)) {
                    com.smartqasa.view.connection.ViewError.MISSING.name ->
                        link(R.string.no_view, R.string.no_view_help, R.drawable.ic_server, R.id.registerView) {
                            close()
                            retryRegistration()
                        }
                    com.smartqasa.view.connection.ViewError.AUTHORIZATION.name ->
                        link(R.string.session, R.string.session_help, R.drawable.ic_server, R.id.registerView) {
                            close()
                            signIn()
                        }
                }
            }
            val changeHome = !kiosk || !protection.locked
            if (saved.canEditServer || changeHome) category(
                if (saved.canEditServer) R.string.server_settings else R.string.dashboard_settings,
                if (saved.canEditServer) R.string.server_summary else R.string.dashboard_summary,
                R.drawable.ic_server, R.id.dashboardSettings) {
                if (saved.canEditServer) {
                    val names = RegistrationLabels(activity).read(saved)
                    serverTitle(names.serverName)
                    section(R.string.registration_heading, inset = true)
                    serverRow(R.string.server_name, names.serverName, R.drawable.ic_server)
                    serverRow(R.string.device_label, names.deviceName, if (kiosk) R.drawable.ic_display else R.drawable.ic_phone)
                    section(R.string.connection_info, inset = true)
                    val network = saved.network
                    val label = when {
                        network == HomeNetwork.ETHERNET -> activity.getString(R.string.home_ethernet)
                        network == HomeNetwork.VPN -> activity.getString(R.string.home_vpn)
                        HomeNetwork.isWired(network) -> activity.getString(R.string.home_wired)
                        HomeNetwork.trusted(network) -> network?.removePrefix(HomeNetwork.WIFI)
                        else -> null
                    }
                    fun entry(title: Int, value: String?, icon: Int, id: Int) =
                        serverRow(title, value ?: activity.getString(R.string.address_not_set), icon, id) {
                            close()
                            if (id == R.id.editNetwork) connection(R.id.dashboardSettings) else serverAddress(id)
                        }
                    val external = saved.remote ?: saved.primaryExternal
                    val security = when {
                        saved.localHttp == null -> R.string.server_encrypted
                        HomeNetwork.trusted(network) -> R.string.server_secure_home
                        external != null -> R.string.server_encrypted
                        network == HomeNetwork.LESS_SECURE -> R.string.server_allow_any
                        else -> R.string.address_not_set
                    }
                    serverRow(R.string.dashboard_route, label(route), R.drawable.ic_connection)
                    entry(R.string.external_title, if (!saved.cloud) external
                        else activity.getString(R.string.external_switch), R.drawable.ic_globe, R.id.editExternal)
                    entry(R.string.home_network_label, label, R.drawable.ic_wifi, R.id.homeNetwork)
                    entry(R.string.internal_url, saved.internalOrigin ?: saved.dashboard.takeIf { it.local }?.origin,
                        R.drawable.ic_display, R.id.editInternal)
                    entry(R.string.connection_security, activity.getString(security), R.drawable.ic_lock, R.id.editNetwork)
                    if (saved.localHttp != null) serverRow(R.string.local_access,
                        label(if (saved.localAccess) R.string.feature_access_on else R.string.feature_access_off),
                        R.drawable.ic_lock)
                }
                if (!changeHome) return@category
                section(R.string.home_server, inset = saved.canEditServer)
                addressRow(R.string.change_server, if (saved.canEditServer) activity.getString(R.string.change_home_detail)
                    else saved.dashboard.origin, R.id.changeServer) {
                    close()
                    changeServer()
                }
                addressRow(R.string.dashboard_path, saved.dashboard.path, R.id.dashboardPath) {
                    form.path(saved, canEdit = {
                        page === this && isShowing && (!kiosk || !protection.locked)
                    }) { save(it); refresh() }
                }
            }
            if (!saved.canEditServer && saved.canEditConnection) link(R.string.connection_security, R.string.connection_summary,
                R.drawable.ic_connection, R.id.editNetwork) {
                close()
                connection(null)
            }
            link(R.string.dashboard_home, if (kiosk && protection.locked) 0 else route, R.drawable.ic_dashboard, R.id.returnHome) {
                close()
                dashboard()
            }

            group(R.string.device_section)
            if (!kiosk) {
                link(R.string.sound_only, R.string.device_summary, R.drawable.ic_settings, R.id.deviceControls) {
                    activity.showVolumeAdjustments(levels, protection, kiosk = false)
                }
            } else {
                category(R.string.display_sound, R.string.device_display_summary, R.drawable.ic_settings, R.id.deviceControls) {
                    row(R.string.volume_adjustments, id = R.id.volumeAdjustments) {
                        activity.showVolumeAdjustments(levels, protection, kiosk = true)
                    }
                    section(R.string.display_section)
                    val brightness = screen.dashboardBrightness
                    row(R.string.brightness, if (brightness == 0) label(R.string.follow_system)
                        else activity.getString(R.string.percent, brightness), R.id.brightnessSetting) {
                        brightnessSlider(brightness) { setBrightness(it); refresh() }
                    }
                    toggleRow(R.string.screen_awake, mode.keepAwake, R.id.keepAwake, R.string.awake_summary) {
                        save(saved.copy(display = mode.copy(keepAwake = !mode.keepAwake)))
                        refresh()
                    }
                    if (Product.kiosk) tabletDisplayRows()
                    row(R.string.screen_black, id = R.id.blankDisplay) { close(); screen.blank() }
                }
            }
            if (!saved.credential.isNullOrBlank()) category(R.string.assist, R.string.assist_summary,
                R.drawable.ic_assist, R.id.assistSettings) {
                assistRows(activity, saved, routes) {
                    page === this && read()?.sameDelivery(saved) == true &&
                        activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
                }
            }
            category(R.string.messages_section, R.string.notifications_summary, R.drawable.ic_bell, R.id.messageSettings) {
                localRows(saved, R.id.messageSettings)
                if (saved.localAccess && saved.network?.startsWith(HomeNetwork.WIFI) == true &&
                    (!LocationSharing.background(activity) ||
                        activity.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED)) {
                    row(R.string.background_wifi, detail = R.string.background_wifi_detail) { permissions() }
                }
                val messages = options.enabled(saved, "messages")
                val permitted = options.permitted()
                toggleRow(R.string.notifications, messages,
                    detail = if (messages && !permitted) R.string.messages_inactive else R.string.notice_summary) {
                    toggle(saved, "messages")
                }
                if (messages && saved.deliveryEnabled) {
                    fun option(key: String, title: Int, detail: Int) {
                        val enabled = options.enabled(saved, key)
                        toggleRow(title, enabled, detail = detail) {
                            fun change() {
                                val live = read() ?: return
                                if (!live.sameDelivery(saved) || !options.enabled(live, "messages")) return
                                options.set(live, key, !enabled)
                                refresh()
                            }
                            if (key == "speech" && !enabled) confirm(title, R.string.speech_notice, ::change)
                            else change()
                        }
                    }
                    option("actions", R.string.notice_actions, R.string.notice_actions_detail)
                    option("images", R.string.notice_images, R.string.notice_images_detail)
                    option("speech", R.string.notice_speech, R.string.notice_speech_detail)
                    if (permitted && !protection.locked) row(R.string.notice_channels) {
                        if (!protection.locked) runCatching {
                            activity.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                .putExtra(Settings.EXTRA_APP_PACKAGE, activity.packageName))
                        }.onFailure { permissions() }
                    }
                }
                val finder = options.enabled(saved, "find")
                val detail = when {
                    ManagedGrant.FINDER in saved.pending -> R.string.awaiting_local
                    finder && !permitted -> R.string.finder_inactive
                    finder && !options.audible() -> R.string.finder_channel
                    else -> R.string.find_summary
                }
                toggleRow(R.string.find_phone, finder || ManagedGrant.FINDER in saved.pending, R.id.findPhone, detail) {
                    if (ManagedGrant.FINDER in saved.pending) {
                        save(saved.copy(pending = saved.pending - ManagedGrant.FINDER))
                        refresh()
                    } else toggle(saved, "find")
                }
                val blocked = (messages || finder) && !permitted
                if (blocked) {
                    row(R.string.finder_permission, id = R.id.finderPermission) {
                        if (Build.VERSION.SDK_INT >= 33 && activity.checkSelfPermission(
                                Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
                            requestNotifications(saved, if (finder) "find" else "messages", fromSetup = false)
                        else permissions()
                    }
                }
                if (blocked || finder && !options.audible()) row(R.string.finder_settings) { permissions() }
            }
            if (registered) category(R.string.sharing_settings, R.string.sharing_summary,
                R.drawable.ic_location, R.id.sharingSettings) {
                statusRows(saved)
                section(R.string.automations_section)
                val state = when {
                    !saved.shareLocation || !LocationSharing.permitted(activity) -> R.string.option_off
                    !LocationSharing.enabled(saved) -> R.string.location_paused_label
                    else -> R.string.option_on
                }
                row(R.string.location_option, label(state), R.id.locationSettings) {
                    close()
                    location()
                }
                locationOptions.rows(this)
            }

            if (kiosk) group(R.string.management)
            if (kiosk && Product.managed) category(R.string.tablet_apps, R.string.tablet_apps_summary,
                R.drawable.ic_apps, R.id.tabletApps) {
                apps.rows(this)
                packages.rows(this)
            }
            if (kiosk) category(R.string.kiosk_settings, when {
                protection.lock.active -> R.string.protection_enabled
                !protection.lock.owned || protection.lock.pinned -> R.string.protection_drawer_unavailable
                protection.locked -> R.string.protection_drawer_check
                else -> R.string.kiosk_settings_summary
            },
                R.drawable.ic_kiosk, R.id.kioskMode) {
                protection.settings(this, homeApp)
                if (Product.kiosk) toggleRow(R.string.recovery, protection.recovery, detail = R.string.recovery_summary) {
                    protection.chooseRecovery()
                }
                val owner = ManagedDevice(activity).isOwner()
                if (owner) {
                    section(R.string.management)
                    row(R.string.device_owner, label(R.string.owner_active)) {
                        MaterialAlertDialogBuilder(activity).setTitle(R.string.owner_active)
                            .setMessage(R.string.owner_detail).setPositiveButton(R.string.close, null)
                            .show().inControls(activity)
                    }
                }
                if (!Product.kiosk) return@category
                section(R.string.launcher_section)
                val home = homeApp.isCurrent()
                fun chooseHome(stopStartup: Boolean = false) {
                    if (protection.locked) activity.note(R.string.stop_first)
                    else if (homeApp.managedHome) {
                        activity.confirm(R.string.change_home, R.string.home_release_info, R.string.change_home) {
                            if (isShowing && activity.kioskDrawer === this && !protection.locked &&
                                activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                                close()
                                homeApp.changeManagedHome(stopStartup)
                            }
                        }
                    }
                    else { close(); homeApp.choose(stopStartup) }
                }
                val bootDetail = when {
                    home -> R.string.start_on_boot_is_home
                    owner -> R.string.start_on_boot_managed
                    else -> R.string.start_on_boot_choose_home
                }
                toggleRow(R.string.start_on_boot, home || (owner && protection.startOnBoot),
                    R.id.startOnBoot, bootDetail) {
                    if (owner && !home) {
                        protection.startOnBoot = !protection.startOnBoot
                        refresh()
                    } else chooseHome(stopStartup = owner && home)
                }
                if (owner) {
                    toggleRow(R.string.home_on_protection, homeApp.useOnProtection,
                        R.id.homeOnProtection, R.string.home_on_protection_detail) {
                        homeApp.useOnProtection = !homeApp.useOnProtection
                        refresh()
                    }
                    row(if (home || homeApp.managedHome) R.string.change_home else R.string.use_home, id = R.id.homeApp) {
                        chooseHome()
                    }
                }
            }
            if (kiosk && Product.kiosk) category(R.string.remote_settings, R.string.remote_summary, R.drawable.ic_remote, R.id.remoteSettings) {
                localRows(saved, R.id.remoteSettings)
                section(R.string.remote_section)
                fun level(grant: ManagedGrant, label: Int, id: Int, detail: Int) {
                    val audio = grant == ManagedGrant.VOLUME
                    val waiting = grant in saved.pending
                    toggleRow(label, waiting || (if (audio) saved.remoteAudio else saved.remoteDisplay),
                        id, if (waiting) R.string.awaiting_local else detail) {
                        if (waiting) {
                            save(saved.copy(pending = saved.pending - grant))
                            refresh()
                        } else remote(saved, audio)
                    }
                }
                level(ManagedGrant.DISPLAY, R.string.remote_display, R.id.remoteDisplay, R.string.remote_display_summary)
                level(ManagedGrant.VOLUME, R.string.remote_audio, R.id.remoteAudio, R.string.remote_audio_summary)
                if (Product.managed) {
                    val ready = protection.lock.remoteReady
                    val waiting = ManagedGrant.PROTECTION in saved.pending
                    val reason = when {
                        waiting -> R.string.awaiting_local
                        !protection.lock.owned -> R.string.lock_denied
                        !ready -> R.string.remote_protection_pin
                        !saved.reports -> R.string.remote_protection_status
                        else -> R.string.remote_protection_summary
                    }
                    toggleRow(R.string.remote_protection, saved.remoteProtection || waiting, R.id.remoteProtection, reason,
                        enabled = waiting || saved.remoteProtection || ready && saved.reports && registered) {
                        if (saved.remoteProtection || waiting) {
                            save(saved.copy(remoteProtection = false, pending = saved.pending - ManagedGrant.PROTECTION))
                            refresh()
                        } else withAccess(saved, R.id.remoteSettings) { home ->
                            activity.confirm(R.string.remote_protection, R.string.remote_protection_explain,
                                R.string.enable_option) {
                                val live = read() ?: return@confirm
                                if (page?.isShowing == true && home.sameDelivery(live) && live.reports &&
                                    live.deliveryEnabled && protection.lock.remoteReady)
                                    save(live.copy(remoteProtection = true))
                                page?.refresh()
                            }
                        }
                    }
                }
                val pendingCapture = ManagedGrant.CAPTURE in saved.pending
                toggleRow(R.string.dashboard_capture, saved.capture || pendingCapture, R.id.dashboardCapture,
                    if (pendingCapture) R.string.awaiting_local else R.string.capture_summary) {
                    if (saved.capture || pendingCapture) {
                        save(saved.copy(capture = false, pending = saved.pending - ManagedGrant.CAPTURE))
                        refresh()
                    } else withAccess(saved, R.id.remoteSettings) { current ->
                        fun authorize(home: Configuration) {
                            activity.confirm(R.string.dashboard_capture, R.string.capture_explain,
                                R.string.capture_allow) {
                                val live = read() ?: return@confirm
                                if (home.sameDelivery(live) && live.display.kiosk && live.reports && live.dashboard.url == home.dashboard.url)
                                    save(live.copy(capture = true))
                                page?.refresh()
                            }
                        }
                        if (current.reports) authorize(current)
                        else confirm(R.string.capture_reports, R.string.report_detail) {
                            val updated = current.copy(reports = true)
                            save(updated)
                            page?.refresh()
                            authorize(updated)
                        }
                    }
                }
                if (ManagedGrant.MAINTENANCE in saved.pending) {
                    toggleRow(R.string.maintenance, true, R.id.maintenance, R.string.awaiting_local) {
                        save(saved.copy(pending = saved.pending - ManagedGrant.MAINTENANCE))
                        refresh()
                    }
                } else row(R.string.maintenance, label(if (saved.commands) R.string.option_on else R.string.option_off),
                    R.id.maintenance, if (saved.commands && !saved.reports) R.string.admin_wait_status
                    else R.string.maintenance_summary) {
                    if (saved.commands) maintenance() else withAccess(saved, R.id.remoteSettings) { maintenance() }
                }
                if (Product.managed && ManagedDevice(activity).canReboot()) {
                    val pendingReboot = ManagedGrant.REBOOT in saved.pending
                    toggleRow(R.string.remote_reboot, saved.remoteReboot || pendingReboot, R.id.remoteReboot,
                        when {
                            pendingReboot -> R.string.awaiting_local
                            saved.remoteReboot && !saved.reports -> R.string.admin_wait_status
                            else -> R.string.reboot_summary
                        }) {
                        if (saved.remoteReboot || pendingReboot) {
                            save(saved.copy(remoteReboot = false, pending = saved.pending - ManagedGrant.REBOOT))
                            refresh()
                        } else withAccess(saved, R.id.remoteSettings) { home ->
                            activity.confirm(R.string.remote_reboot, R.string.reboot_allow, R.string.enable_option) {
                                val live = read() ?: return@confirm
                                if (page?.isShowing == true && home.sameDelivery(live) && live.deliveryEnabled &&
                                    ManagedDevice(activity).canReboot()) save(live.copy(remoteReboot = true))
                                page?.refresh()
                            }
                        }
                    }
                }
            }
            Distribution.settings(this, activity, saved, { localRows(saved, R.id.viewUpdates) },
                { next -> withAccess(saved, R.id.viewUpdates, next) }) {
                save(it)
                refresh()
            }
            group(R.string.system_section)
            if (tablet) category(R.string.permission_review, R.string.permission_review_summary,
                R.drawable.ic_lock, R.id.permissionReview) { review?.render(this, protection.lock.active) }
            if (registered) category(R.string.diagnostic_settings, R.string.diagnostic_summary,
                R.drawable.ic_connection, R.id.diagnosticSettings) {
                diagnostics.rows(this, saved, locationOptions)
            }
            if (registered) nfcRows(activity, saved)
            if (!Product.kiosk) personalSecurityRows(activity, saved)
            if (!tablet) systemSettings(androidSettingsAllowed) {
                if (page === this && settingsFocused && !protection.pin.showing && apps.openAndroidSettings()) close()
            }
            category(R.string.help_privacy, if (kiosk) R.string.help_summary else R.string.help_reset_summary,
                R.drawable.ic_information, R.id.helpPrivacy) {
                row(R.string.help, id = R.id.help) { activity.signInHelp(kiosk).inControls(activity) }
                row(R.string.privacy_policy, id = R.id.privacyPolicy) { activity.showPrivacyPolicy() }
                if (!kiosk) row(R.string.clear_data, id = R.id.clear) { form.confirmReset() }
            }
        }.also { dialog ->
            dialog.setOnDismissListener {
                if (page === dialog) {
                    review?.cancel()
                    page = null
                }
            }
            dialog.show()
            category?.let(dialog::openSetting)
        }
    }

    private fun DeviceSettings.launchFromDrawer(open: () -> Boolean) {
        if (page === this && isShowing && !protection.pin.showing &&
            activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) && open()) close()
    }

    private fun exit(drawer: DeviceSettings, unavailable: Int = R.string.home_unavailable,
        leave: () -> Boolean = { homeApp.exit() }) {
        fun current() = page === drawer && drawer.isShowing && !activity.isFinishing &&
            activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        val lock = protection.lock
        if (!current() || lock.changing) return
        activity.lifecycleScope.launch {
            val ready = lock.pauseForExit()
            if (ready && current() && leave()) {
                close()
                return@launch
            }
            if (current()) activity.note(if (ready) unavailable else R.string.exit_restricted)
            if (lock.managed && !lock.locked && activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
                protection.resume()
        }
    }

    fun setBrightness(value: Int): Outcome {
        val saved = read() ?: return Outcome.DENIED
        if (!saved.display.kiosk || value !in 0..100) return Outcome.DENIED
        save(saved.copy(display = saved.display.copy(brightness = value)))
        screen.manualBrightness()
        return Outcome.APPLIED
    }

    private fun brightnessSlider(value: Int, apply: (Int) -> Unit) {
        val panel = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (24 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad / 2, pad, pad / 2)
        }
        val percent = TextView(activity).apply { textSize = 18f }
        // Zero is the stored "follow Android" choice, never a manual brightness.
        // Opening and accepting the editor without moving the thumb must keep that choice.
        var selected = value
        val slider = SeekBar(activity).apply {
            id = R.id.brightnessSlider
            min = 1
            max = 100
            progress = if (value == 0) systemBrightness() else value
            contentDescription = label(R.string.brightness)
        }
        percent.text = activity.getString(if (value == 0) R.string.system_percent
            else R.string.percent, slider.progress)
        panel.addView(percent)
        panel.addView(slider, -1, (56 * activity.resources.displayMetrics.density).toInt())
        val editor = MaterialAlertDialogBuilder(activity).setTitle(R.string.brightness).setView(panel)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.apply_value) { _, _ -> apply(selected) }
            .setNeutralButton(R.string.use_system) { _, _ -> apply(0) }
            .create()
        val settings = page?.window
        editor.window?.viewBrightness(activity.window.attributes.screenBrightness)
        slider.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, progress: Int, user: Boolean) {
                selected = progress
                percent.text = activity.getString(R.string.percent, progress)
                // Preview in the two windows in front of the dashboard. Only Apply
                // changes its configuration, so Back and Cancel need no write.
                editor.window?.viewBrightness(progress / 100f)
                settings?.viewBrightness(progress / 100f)
            }
            override fun onStartTrackingTouch(bar: SeekBar) = Unit
            override fun onStopTrackingTouch(bar: SeekBar) = Unit
        })
        editor.show()
        editor.inControls(activity) {
            settings?.viewBrightness(activity.window.attributes.screenBrightness)
        }
    }

    private fun systemBrightness(): Int {
        // Use the linear setting to match View's 0..1 window override. This is
        // only a starting position. A missing reading never becomes a saved override.
        val level = runCatching {
            Settings.System.getInt(activity.contentResolver, Settings.System.SCREEN_BRIGHTNESS)
        }.getOrNull() ?: return 50
        return (level * 100f / 255).roundToInt().coerceIn(1, 100)
    }

    private fun permissions() {
        if (Product.kiosk && read()?.display?.kiosk == true) {
            page?.takeIf { it.isShowing && activity.kioskDrawer === it }?.openSetting(R.id.permissionReview)
            return
        }
        if (protection.locked) return activity.note(R.string.stop_first)
        runCatching { activity.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.parse("package:" + activity.packageName))) }.onFailure { activity.note(R.string.not_supported) }
    }

    /** Only a tap in the unlocked tablet drawer may temporarily leave Lock Task.
     * Resolve View's own system App info page before pausing protection. The
     * managed policy stays configured and MainActivity restores it on resume. */
    private fun openAppPermissions() {
        val drawer = page ?: return
        fun current() = activity.kioskDrawer === drawer && drawer.isShowing && !requestingPermissions &&
            !protection.pin.showing && protection.pin.verifier.enabled && read()?.display?.kiosk == true
        if (!current()) return
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", activity.packageName, null))
        val target = activity.packageManager.resolveActivity(intent,
            PackageManager.MATCH_DEFAULT_ONLY or PackageManager.MATCH_SYSTEM_ONLY)?.activityInfo
        if (target == null || !target.exported || !target.enabled || !target.applicationInfo.enabled)
            return activity.note(R.string.android_settings_unavailable)
        intent.setClassName(target.packageName, target.name)
        exit(drawer, R.string.android_settings_unavailable) {
            current() && runCatching { activity.startActivity(intent) }.isSuccess
        }
    }

    private fun syncBackgroundConnection(home: Configuration, request: Boolean) {
        AlertService.sync(activity, home)
        if (request && Build.VERSION.SDK_INT >= 33 &&
            activity.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            pending = Pending("background_connection", home.installId, false)
            notices.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    private fun DeviceSettings.statusRows(saved: Configuration) {
        section(R.string.status_sharing)
        if (com.smartqasa.view.mobile.Delivery.statusRejected(saved)) description(R.string.status_rejected)
        fun toggleReports() {
            val latest = read() ?: return
            if (latest.installId != saved.installId || latest.display.kiosk != saved.display.kiosk) return
            save(latest.copy(reports = !saved.reports))
            refresh()
        }
        toggleRow(R.string.share_status, saved.reports, R.id.reports, R.string.status_summary) {
            if (saved.reports) toggleReports()
            else confirm(R.string.reports, R.string.report_detail, ::toggleReports)
        }
        val plan = SensorPlan.read(activity, saved)
        row(R.string.sensor_frequency, label(plan.frequency.label), R.id.sensorFrequency,
            R.string.sensor_frequency_detail) {
            val choices = arrayOf(label(R.string.sensor_normal_detail), label(R.string.sensor_charging_detail),
                label(R.string.sensor_always_detail))
            MaterialAlertDialogBuilder(activity).setTitle(R.string.sensor_frequency)
                .setSingleChoiceItems(choices, SensorPlan.read(activity, saved).frequency.ordinal) { dialog, index ->
                    dialog.dismiss()
                    val latest = read()?.takeIf { saved.sameDelivery(it) } ?: return@setSingleChoiceItems
                    SensorPlan.set(activity, latest, mode = SensorFrequency.entries[index])
                    Delivery.sensorSettingsChanged()
                    refresh()
                }.setNegativeButton(R.string.close, null).show().inControls(activity)
        }
        fun background(home: Configuration, enable: Boolean) {
            val latest = read()?.takeIf { it.reports && home.sameDelivery(it) } ?: return
            SensorPlan.set(activity, latest, background = enable)
            Delivery.sensorSettingsChanged()
            syncBackgroundConnection(latest, enable)
            refresh()
        }
        toggleRow(R.string.sensor_background, plan.background, R.id.backgroundSensors,
            R.string.sensor_background_detail, enabled = saved.reports) {
            if (plan.background) background(saved, false)
            else withAccess(saved, R.id.sharingSettings) { home ->
                confirm(R.string.sensor_background, R.string.sensor_background_allow) { background(home, true) }
            }
        }
        if (plan.background && !options.permitted()) description(R.string.sensor_background_limited)
        if (!Product.kiosk && !saved.display.kiosk) {
            val count = activity.getString(R.string.phone_sensors_count, saved.phoneSensors.size, PhoneSensorChoices.allKeys.size)
            detailRow(R.string.phone_sensors, count, R.id.phoneSensors, R.string.phone_sensors_summary) {
                phoneSensorRows()
            }
        }
        row(R.string.status_disclosure, id = R.id.reportDetail) {
            MaterialAlertDialogBuilder(activity).setTitle(R.string.status_disclosure)
                .setMessage(R.string.report_detail).setPositiveButton(R.string.close, null)
                .show().inControls(activity)
        }
    }

    private fun DeviceSettings.phoneSensorRows() {
        val saved = read()?.takeIf { it.registered && !it.display.kiosk && !Product.kiosk } ?: return
        description(if (saved.reports) R.string.phone_sensors_help else R.string.phone_sensors_paused)
        val basic = PhoneSensorChoices.groups.entries.associate { (id, choices) ->
            label(id) to choices.mapValues { label(it.value) }
        }
        for ((group, choices) in (basic + ExtraPhoneSensors.groups).toSortedMap()) {
            val count = activity.getString(R.string.phone_sensors_count,
                choices.keys.count { it in saved.phoneSensors }, choices.size)
            sensorGroup(group, count) { sensorRows(group, choices) }
        }
    }

    private fun DeviceSettings.sensorRows(group: String, choices: Map<String, String>) {
        val saved = read()?.takeIf { it.registered && !it.display.kiosk && !Product.kiosk } ?: return
        if (!saved.reports) description(R.string.phone_sensors_paused)
        extraSensors.hint(group).takeIf { it != 0 }?.let { description(it) }
        if (!saved.secureHome && choices.keys.any(PhoneSensorChoices::needsEncryption))
            description(R.string.sensor_encryption)
        for ((key, name) in choices) {
            val selected = key in saved.phoneSensors
            val detail = when (key) {
                "phone_wifi_connected" -> label(R.string.phone_wifi_connected_detail)
                "phone_screen_brightness" -> label(R.string.phone_screen_brightness_detail)
                "phone_public_ip" -> label(R.string.sensor_external_ip)
                "phone_geocoded_location" -> label(R.string.sensor_street)
                else -> ""
            }
            sensorSwitch(name, selected, detail) {
                fun applyChoice(allowed: Boolean) {
                    val latest = read() ?: return
                    if (latest.reports != saved.reports || !saved.sameDelivery(latest) ||
                        (key in latest.phoneSensors) != selected) return
                    if (!allowed) return activity.note(R.string.sensor_unavailable)
                    val next = if (selected) latest.phoneSensors - key else latest.phoneSensors + key
                    save(latest.copy(phoneSensors = next))
                    if (isShowing) refresh()
                }
                if (selected) applyChoice(true) else extraSensors.request(key, ::applyChoice)
            }
        }
    }

    private fun DeviceSettings.localRows(saved: Configuration, category: Int) {
        if (!saved.registered || saved.localHttp == null) return
        val trusted = HomeNetwork.trusted(saved.network)
        val matches = trusted && routes.currentFor(saved.network) == saved.network
        section(R.string.delivery_section)
        toggleRow(R.string.local_access, saved.localAccess, R.id.localAccess, when {
            !trusted -> R.string.local_needs_network
            !matches -> R.string.local_away
            saved.localAccess -> R.string.local_access_on
            else -> R.string.local_access_off
        }) {
            if (saved.localAccess) {
                if (!saved.httpOnly) save(saved.copy(localAccess = false))
                else activity.confirm(R.string.local_access, R.string.local_stop, R.string.local_disable) {
                    options.set(saved, "find", false)
                    save(saved.copy(localAccess = false, commands = false, remoteAudio = false,
                        remoteDisplay = false, remoteUpdates = false, remoteReboot = false))
                    page?.refresh()
                }
                page?.refresh()
            } else allowLocal(saved, category) {}
        }
        if (!matches) row(R.string.connection_security, id = R.id.localNetwork) { close(); connection(category) }
        if (!activity.canReachLocalHomes()) row(R.string.local_permission, detail = R.string.local_permission_detail) {
            permissions()
        }
    }

    private fun withAccess(saved: Configuration, category: Int, action: (Configuration) -> Unit) {
        when {
            !saved.registered -> activity.note(R.string.maintenance_register)
            saved.deliveryEnabled -> action(saved)
            else -> allowLocal(saved, category, action)
        }
    }

    private fun allowLocal(saved: Configuration, category: Int, action: (Configuration) -> Unit) {
        val endpoint = saved.localHttp ?: return
        fun matches() = HomeNetwork.trusted(saved.network) && routes.currentFor(saved.network) == saved.network
        if (!matches()) {
            activity.confirm(R.string.choose_home_network, R.string.local_trust_detail, R.string.connection_security) {
                close()
                connection(category)
            }
            return
        }
        if (!activity.canReachLocalHomes()) return activity.note(R.string.local_permission_detail)
        val network = when (saved.network) {
            HomeNetwork.VPN -> label(R.string.home_vpn)
            HomeNetwork.ETHERNET -> label(R.string.home_ethernet)
            else -> if (HomeNetwork.isWired(saved.network)) label(R.string.home_wired)
                else saved.network.orEmpty().removePrefix(HomeNetwork.WIFI)
        }
        MaterialAlertDialogBuilder(activity).setTitle(R.string.local_ask)
            .setMessage(buildString {
                append(activity.getString(R.string.local_risk, endpoint.origin, network))
                if (saved.pending.isNotEmpty()) {
                    append("\n\n").append(label(R.string.pending_local_info))
                    saved.pending.forEach { grant ->
                        append("\n• ").append(label(when (grant) {
                            ManagedGrant.UPDATES -> R.string.software_updates_label
                            ManagedGrant.MAINTENANCE -> R.string.maintenance
                            ManagedGrant.REBOOT -> R.string.remote_reboot
                            ManagedGrant.CAPTURE -> R.string.dashboard_capture
                            ManagedGrant.FINDER -> R.string.find_phone
                            ManagedGrant.DISPLAY -> R.string.remote_display
                            ManagedGrant.VOLUME -> R.string.remote_audio
                            ManagedGrant.PROTECTION -> R.string.remote_protection
                            ManagedGrant.APPS -> R.string.app_management_label
                        }))
                    }
                }
            })
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.local_allow) { _, _ ->
                val current = read() ?: return@setPositiveButton
                if (!saved.sameDelivery(current) || !matches() || !activity.canReachLocalHomes()) {
                    activity.note(R.string.local_away)
                    return@setPositiveButton
                }
                val local = current.copy(localAccess = true)
                if (!local.localAccess || current.pending != saved.pending) return@setPositiveButton
                val approved = if (current.pending.isEmpty()) local else {
                    val grants = if (ManagedDevice(activity).isOwner()) current.pending
                        else current.pending.filterNotTo(mutableSetOf()) { it.ownerOnly }
                    if (ManagedGrant.FINDER in grants) options.set(local, "find", true)
                    local.withManagedChoices(grants)
                }
                save(approved)
                page?.refresh()
                action(approved)
            }.show().inControls(activity)
    }

    private fun remote(saved: Configuration, audio: Boolean) {
        val active = if (audio) saved.remoteAudio else saved.remoteDisplay
        fun change(home: Configuration) {
            save(if (audio) home.copy(remoteAudio = !active) else home.copy(remoteDisplay = !active))
            page?.refresh()
        }
        if (active) change(saved)
        else withAccess(saved, R.id.remoteSettings) { home ->
            activity.confirm(if (audio) R.string.remote_audio else R.string.remote_display,
                if (audio) R.string.remote_audio_detail else R.string.remote_display_detail,
                R.string.remote_enable) { change(home) }
        }
    }

    fun offerNotifications(saved: Configuration) {
        if (options.takeInitialPermission(saved)) {
            if (Build.VERSION.SDK_INT >= 33 && activity.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                    != PackageManager.PERMISSION_GRANTED) {
                pending = Pending("initial", saved.installId, true)
                notices.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
            return
        }
        activity.notificationOffer(saved) {
            if (read()?.installId == saved.installId) requestNotifications(saved, "messages", fromSetup = true)
        }
    }

    private fun toggle(saved: Configuration, key: String) {
        if (options.enabled(saved, key)) return alerts(saved, key, false)
        val finder = key == "find"
        fun offer(home: Configuration) {
            confirm(if (finder) R.string.find_phone else R.string.notifications,
                if (finder) R.string.find_allow else messageDetail(home)) {
                requestNotifications(home, key, fromSetup = false)
            }
        }
        if (!finder && saved.foregroundTextOnly) offer(saved) else withAccess(saved, R.id.messageSettings, ::offer)
    }

    private fun requestNotifications(saved: Configuration, key: String, fromSetup: Boolean) {
        if (Build.VERSION.SDK_INT >= 33 &&
            activity.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            pending = Pending(key, saved.installId, fromSetup)
            notices.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else alerts(saved, key, true, fromSetup)
    }

    private fun alerts(saved: Configuration, key: String, active: Boolean, fromSetup: Boolean = false) {
        if (active && !options.permitted()) { activity.note(R.string.notice_unavailable); return }
        options.set(saved, key, active)
        AlertService.sync(activity, saved)
        if (!fromSetup) page?.refresh()
    }

    private fun motion(enabled: Boolean) {
        prefs.edit { putBoolean("motion", enabled) }
        page?.refresh()
    }

    fun offerMotion() {
        if (read()?.display?.kiosk != true || prefs.contains("motion") || !screen.hasCamera ||
            activity.shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)) return
        askForCamera(initial = true)
    }

    private fun askForCamera(initial: Boolean = false) {
        val prompt = MaterialAlertDialogBuilder(activity).setTitle(R.string.motion_wake)
            .setMessage(R.string.motion_detail)
            .setNegativeButton(R.string.motion_tap_only) { _, _ -> motion(false) }
            .setPositiveButton(R.string.allow_motion) { _, _ ->
                // An interrupted Android permission request must never count as consent.
                if (initial) motion(false)
                if (read()?.display?.kiosk == true && screen.hasCamera) permission.launch(Manifest.permission.CAMERA)
            }.show()
        if (initial) prompt.getButton(android.content.DialogInterface.BUTTON_POSITIVE).apply {
            isSelected = true
            isFocusedByDefault = true
            backgroundTintList = android.content.res.ColorStateList.valueOf(activity.getColor(R.color.accent))
            setTextColor(activity.getColor(R.color.canvas))
        }
        cameraPrompt = prompt.inControls(activity) {
            if (initial && !prefs.contains("motion")) motion(false)
            cameraPrompt = null
        }
    }

    private fun DeviceSettings.tabletDisplayRows() {
        val camera = screen.hasCamera
        val needsAccess = screen.useMotion && !screen.motionApproved
        val motionInfo = when {
            !camera -> R.string.no_front_camera
            needsAccess -> R.string.motion_needs_permission
            else -> R.string.motion_summary
        }
        toggleRow(R.string.motion_wake, screen.useMotion && camera, R.id.wakeOnMotion,
            motionInfo, enabled = camera) {
            if (screen.useMotion) motion(false) else askForCamera()
        }
        if (camera && needsAccess)
            row(R.string.allow_motion) { askForCamera() }
        row(R.string.background_photo, label(if (screen.customPhoto) R.string.custom_photo else R.string.default_art),
            detail = R.string.photo_summary) {
            activity.menu(R.string.background_photo, listOf(
                label(R.string.choose_photo) to {
                    if (protection.locked) activity.note(R.string.stop_first)
                    else runCatching { picture.launch("image/*") }.onFailure { activity.note(R.string.not_supported) }
                },
                label(R.string.default_art) to { screen.picture(null) { refresh() } },
            ))
        }
        row(R.string.wallpaper) {
            activity.menu(R.string.wallpaper, listOf(
                R.string.wallpaper_home to WallpaperManager.FLAG_SYSTEM,
                R.string.wallpaper_lock to WallpaperManager.FLAG_LOCK,
                R.string.wallpaper_both to (WallpaperManager.FLAG_SYSTEM or WallpaperManager.FLAG_LOCK)
            ).map { (name, target) ->
                label(name) to { activity.confirm(name, R.string.wallpaper_prompt, R.string.apply_value) {
                    screen.wallpaper(target)
                } }
            })
        }
    }
}
