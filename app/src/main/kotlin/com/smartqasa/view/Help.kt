package com.smartqasa.view

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.view.View
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AlertDialog
import androidx.core.net.toUri
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat.Type
import androidx.core.view.updatePadding
import com.google.android.material.dialog.MaterialAlertDialogBuilder

fun ComponentActivity.fitScreen(root: View) {
    enableEdgeToEdge()
    ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
        val safe = insets.getInsets(Type.systemBars() or Type.displayCutout() or Type.ime())
        view.updatePadding(left = safe.left, top = safe.top, right = safe.right, bottom = safe.bottom)
        insets
    }
    setContentView(root)
}

private val helpPages = listOf(
    R.string.owner_help to "https://www.home-assistant.io/docs/locked_out/",
    R.string.nabu_help to "https://account.nabucasa.com/forgot-password",
)

fun Activity.signInHelp(kiosk: Boolean): AlertDialog {
    val dialog = MaterialAlertDialogBuilder(this)
        .setTitle(R.string.help)
        .setMessage(if (kiosk) R.string.help_kiosk else R.string.help_text)
        .setPositiveButton(R.string.close, null)
    if (!kiosk) {
        dialog.setNeutralButton(R.string.recovery_links) { _, _ ->
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.recovery_links)
                .setItems(helpPages.map { getString(it.first) }.toTypedArray()) { _, index ->
                    openExternal(helpPages[index].second)
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
    }
    return dialog.show()
}

fun Activity.openExternal(address: String) {
    try {
        startActivity(Intent(Intent.ACTION_VIEW, address.toUri()).addCategory(Intent.CATEGORY_BROWSABLE))
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(this, R.string.browser_missing, Toast.LENGTH_SHORT).show()
    } catch (_: SecurityException) {
        Toast.makeText(this, R.string.browser_missing, Toast.LENGTH_SHORT).show()
    }
}
