package com.smartqasa.view.kiosk

import android.Manifest.permission
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import com.smartqasa.view.R

/** Android grants only. Opening this page never starts a feature or changes a home's sharing choices. */
internal class PermissionReview(
    private val activity: AppCompatActivity,
    private val openSettings: () -> Unit,
    private val refresh: () -> Unit,
    private val protection: Protection? = null,
    private val hasCamera: () -> Boolean = {
        activity.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_FRONT)
    },
) {
    private class Access(val title: Int, val id: Int, val detail: Int, vararg val permissions: String)

    private var pending: DeviceSettings? = null
    private var controllerAllowed = false
    private val settingsOnly = mutableSetOf<String>()
    val requesting get() = pending != null

    private val launcher = activity.registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        val page = pending
        pending = null
        restorePolicy()
        if (page != null && page === activity.kioskDrawer && page.isShowing) {
            // A blocked Android activity can look like a successful launch and return no answers.
            if (result.isEmpty()) activity.note(R.string.review_unavailable)
            // A false rationale before the first request is normal. Only use it after a denial.
            for ((name, granted) in result) {
                if (!granted && !activity.shouldShowRequestPermissionRationale(name)) settingsOnly.add(name)
            }
            refresh()
        }
    }

    fun cancel() {
        pending = null
        restorePolicy()
        settingsOnly.clear()
    }

    // Android 11+ blocks the system permission activity inside a restricted Lock Task.
    // Reuse the managed, time-limited guest policy. Never allow Settings or an app
    // chosen by the caller here. The platform still asks for every missing grant.
    private fun preparePrompt() {
        val policy = protection?.lock ?: return
        if (Build.VERSION.SDK_INT < 30 || (!policy.managed && !policy.locked)) return
        check(policy.active && policy.remoteReady)
        val handler = checkNotNull(activity.packageManager.resolveActivity(
            Intent("android.content.pm.action.REQUEST_PERMISSIONS"),
            PackageManager.MATCH_SYSTEM_ONLY or PackageManager.MATCH_DEFAULT_ONLY
        )?.activityInfo)
        check(handler.exported && handler.enabled && handler.applicationInfo.enabled &&
            handler.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM != 0 &&
            handler.packageName != activity.packageName && handler.packageName != "android")
        controllerAllowed = true
        AppReturn.begin(activity, policy, handler.packageName, 5)
    }

    private fun restorePolicy() {
        if (!controllerAllowed) return
        controllerAllowed = false
        AppReturn.end(activity)
    }

    private fun supported() = buildList {
        val hardware = activity.packageManager
        if (hardware.hasSystemFeature(PackageManager.FEATURE_MICROPHONE))
            add(Access(R.string.review_mic, R.id.permissionMicrophone, R.string.review_mic_detail,
                permission.RECORD_AUDIO))
        if (hasCamera())
            add(Access(R.string.review_camera, R.id.permissionCamera, R.string.review_camera_detail, permission.CAMERA))
        if (Build.VERSION.SDK_INT >= 33)
            add(Access(R.string.review_alerts, R.id.permissionNotifications, R.string.review_alerts_detail,
                permission.POST_NOTIFICATIONS))
        if (Build.VERSION.SDK_INT >= 37)
            add(Access(R.string.review_network, R.id.permissionLocalNetwork, R.string.review_network_detail,
                permission.ACCESS_LOCAL_NETWORK))
        if (hardware.hasSystemFeature(PackageManager.FEATURE_LOCATION) || hardware.hasSystemFeature(PackageManager.FEATURE_WIFI))
            add(Access(R.string.review_location, R.id.permissionLocation, R.string.review_location_detail,
                permission.ACCESS_COARSE_LOCATION, permission.ACCESS_FINE_LOCATION))
    }

    private fun granted(name: String) = activity.checkSelfPermission(name) == PackageManager.PERMISSION_GRANTED

    // Approximate is a valid grant. Never use a bulk request to upgrade it or request background access.
    private fun allowed(access: Access) = access.permissions.any(::granted)
    private fun needsSettings(access: Access) = access.permissions.all { it in settingsOnly }

    private fun request(page: DeviceSettings, selected: Int? = null) {
        if (requesting || page !== activity.kioskDrawer || !page.isShowing ||
            !activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        val missing = supported().filter { (selected == null || it.id == selected) && !allowed(it) && !needsSettings(it) }
        if (missing.isEmpty()) return refresh()
        pending = page
        try {
            preparePrompt()
            launcher.launch(missing.flatMap { it.permissions.asList() }.toTypedArray())
        } catch (_: RuntimeException) {
            pending = null
            restorePolicy()
            activity.note(R.string.review_unavailable)
            refresh()
        }
    }

    fun render(page: DeviceSettings, kioskProtected: Boolean = false) = with(page) {
        val choices = supported()
        if (choices.any { !allowed(it) && !needsSettings(it) }) {
            row(R.string.review_request_all, id = R.id.requestAllPermissions, detail = R.string.review_request_detail) {
                request(page)
            }
        }
        for (access in choices) {
            if (allowed(access)) {
                val label = when {
                    access.id != R.id.permissionLocation -> R.string.review_allowed
                    granted(permission.ACCESS_FINE_LOCATION) -> R.string.review_precise
                    else -> R.string.review_approximate
                }
                serverRow(access.title, activity.getString(label), 0, access.id)
            } else if (needsSettings(access)) {
                row(access.title, activity.getString(R.string.review_in_settings), access.id, access.detail, openSettings)
            } else {
                row(access.title, activity.getString(R.string.review_request), access.id, access.detail) {
                    request(page, access.id)
                }
            }
        }
        row(R.string.review_app_settings, id = R.id.permissionAppSettings,
            detail = if (kioskProtected) R.string.review_settings_protected else R.string.review_settings_detail,
            action = openSettings)
    }
}
