package com.smartqasa.view.connection

import android.view.Gravity
import android.widget.CheckBox
import androidx.appcompat.app.AppCompatActivity
import com.smartqasa.view.Configuration
import com.smartqasa.view.ManagedGrant
import com.smartqasa.view.Product
import com.smartqasa.view.R
import com.smartqasa.view.mobile.AlertOptions

/** Render first-install choices on the existing registration or Managed setup page. */
internal class InitialAccess(
    private val host: AppCompatActivity, private val page: Page, private val draft: SetupState,
    private val grants: Set<ManagedGrant>,
) {
    init {
        draft.managedChoices = draft.managedChoices?.intersect(grants) ?: grants
    }

    private fun detail(id: Int) = page.copy(host.getString(id)).apply {
        gravity = Gravity.START
        textSize = 15f
    }

    fun choice(grant: ManagedGrant, id: Int, label: Int, explanation: Int): CheckBox {
        val box = page.checkOption(id, host.getString(label), grant in draft.managedChoices.orEmpty())
        box.isEnabled = grant in grants
        box.setOnCheckedChangeListener { _, checked ->
            val selected = draft.managedChoices.orEmpty()
            draft.managedChoices = if (checked) selected + grant else selected - grant
        }
        detail(explanation)
        return box
    }

    fun common(reporting: Boolean): CheckBox? {
        page.checkOption(R.id.setupMessages, host.getString(R.string.notifications), draft.messages)
            .setOnCheckedChangeListener { _, checked -> draft.messages = checked }
        detail(R.string.initial_notifications)
        choice(ManagedGrant.FINDER, R.id.findPhone, R.string.find_phone, R.string.initial_finder)
        if (!Product.kiosk) return null
        choice(ManagedGrant.DISPLAY, R.id.remoteDisplay, R.string.remote_display, R.string.remote_display_summary)
        choice(ManagedGrant.VOLUME, R.id.remoteAudio, R.string.remote_audio, R.string.remote_audio_summary)
        choice(ManagedGrant.MAINTENANCE, R.id.maintenance, R.string.maintenance, R.string.initial_maintenance)
        return choice(ManagedGrant.CAPTURE, R.id.dashboardCapture, R.string.dashboard_capture, R.string.initial_capture)
            .apply { if (!reporting) { isChecked = false; isEnabled = false } }
    }

    companion object {
        fun standardGrants(): Set<ManagedGrant> = if (Product.kiosk)
            ManagedGrant.entries.filterNotTo(mutableSetOf()) { it.ownerOnly }
        else setOf(ManagedGrant.FINDER)

        fun apply(host: AppCompatActivity, home: Configuration, selected: Set<ManagedGrant>,
            messages: Boolean): Configuration {
            val saved = home.withManagedChoices(selected)
            AlertOptions(host).initialize(saved, messages, ManagedGrant.FINDER in selected)
            return saved
        }
    }
}
