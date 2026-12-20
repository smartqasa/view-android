package com.smartqasa.view.provisioning

import android.app.Activity
import android.app.admin.DevicePolicyManager
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.annotation.RequiresApi
import com.smartqasa.view.mobile.ManagedDevice

/** System setup results only. Never consume account, network, dashboard or policy data from a QR. */
class ProvisioningActivity : Activity() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        setResult(RESULT_CANCELED)
        try {
            when (intent.action) {
                DevicePolicyManager.ACTION_GET_PROVISIONING_MODE ->
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) selectMode()
                DevicePolicyManager.ACTION_ADMIN_POLICY_COMPLIANCE ->
                    if (ManagedDevice(this).isOwner()) setResult(RESULT_OK)
            }
        } catch (_: RuntimeException) {
            // Malformed extras or a rejected policy query must never report a successful enrollment.
            setResult(RESULT_CANCELED)
        }
        finish()
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun selectMode() {
        val allowed = intent.getIntegerArrayListExtra(
            DevicePolicyManager.EXTRA_PROVISIONING_ALLOWED_PROVISIONING_MODES
        ) ?: return
        val mode = DevicePolicyManager.PROVISIONING_MODE_FULLY_MANAGED_DEVICE
        if (mode in allowed) {
            setResult(RESULT_OK, Intent().putExtra(DevicePolicyManager.EXTRA_PROVISIONING_MODE, mode))
        }
    }
}
