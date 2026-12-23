package com.smartqasa.view.kiosk

import android.app.KeyguardManager
import android.content.DialogInterface
import android.content.pm.PackageManager
import android.nfc.NdefMessage
import android.nfc.NdefRecord
import android.nfc.NfcAdapter
import android.nfc.NfcManager
import android.nfc.Tag
import android.nfc.tech.Ndef
import android.nfc.tech.NdefFormatable
import android.net.Uri
import android.view.View
import android.view.WindowManager
import android.widget.EditText
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.smartqasa.view.Configuration
import com.smartqasa.view.R
import com.smartqasa.view.SettingsStore
import com.smartqasa.view.mobile.sendTag
import com.smartqasa.view.mobile.validTagId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

/** Only one well-known URI record. Never dispatch a tag to a browser or an external app. */
internal object HomeTag {
    private const val BASE = "https://www.home-assistant.io/tag/"

    fun message(id: String): NdefMessage {
        require(validTagId(id))
        return NdefMessage(NdefRecord.createUri(BASE + Uri.encode(id)))
    }

    fun read(message: NdefMessage?): String? {
        val record = message?.records?.singleOrNull() ?: return null
        if (record.tnf != NdefRecord.TNF_WELL_KNOWN || !record.type.contentEquals(NdefRecord.RTD_URI) ||
            record.id.isNotEmpty()) return null
        val uri = record.toUri()?.toString() ?: return null
        if (!uri.startsWith(BASE)) return null
        val id = Uri.decode(uri.removePrefix(BASE))
        return id.takeIf { validTagId(it) && uri == BASE + Uri.encode(it) }
    }

    fun canWrite(message: NdefMessage, writable: Boolean, capacity: Int) =
        writable && message.byteArrayLength <= capacity
}

internal fun DeviceSettings.nfcRows(activity: AppCompatActivity, saved: Configuration) {
    if (!activity.packageManager.hasSystemFeature(PackageManager.FEATURE_NFC)) return
    val reader = runCatching { activity.getSystemService(NfcManager::class.java)?.defaultAdapter }
        .getOrNull() ?: return
    category(R.string.nfc_settings, R.string.nfc_summary, R.drawable.ic_nfc_tag, R.id.nfcSettings) {
        val actions = NfcOptions(activity, this, reader, saved)
        row(R.string.nfc_scan, id = R.id.nfcScan, detail = R.string.nfc_scan_detail) { actions.start() }
        row(R.string.nfc_write, id = R.id.nfcWrite, detail = R.string.nfc_write_detail) { actions.editId() }
    }
}

/** The reader lives only for a single explicit operation in the unlocked drawer. */
private class NfcOptions(
    private val host: AppCompatActivity,
    private val page: DeviceSettings,
    private val reader: NfcAdapter,
    private val home: Configuration,
) {
    private val store = SettingsStore(host)
    private val keyguard = host.getSystemService(KeyguardManager::class.java)
    private fun registered() = home.registered && !keyguard.isDeviceLocked && store.read()?.sameDelivery(home) == true
    private fun active() = page.isShowing && !host.isFinishing &&
        host.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) && registered()

    fun editId() {
        if (!active()) return
        val input = EditText(host).apply {
            id = R.id.nfcTagId
            setHint(R.string.nfc_tag_id)
            setSingleLine()
            setText(UUID.randomUUID().toString())
            selectAll()
        }
        val dialog = MaterialAlertDialogBuilder(host).setTitle(R.string.nfc_write).setMessage(R.string.nfc_id_help)
            .setView(input).setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.nfc_write, null).show().inControls(host)
        dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener {
            val id = input.text.toString()
            if (validTagId(id)) {
                dialog.dismiss()
                start(HomeTag.message(id))
            } else input.error = host.getString(R.string.nfc_bad_id)
        }
    }

    fun start(message: NdefMessage? = null) {
        if (!active()) return
        if (message == null && !home.deliveryEnabled) return host.note(R.string.persistent_local_required)
        if (!runCatching { reader.isEnabled }.getOrDefault(false)) return host.note(R.string.nfc_off)
        var task: Job? = null
        var stopped = false
        fun stopReader() {
            if (!stopped) {
                stopped = true
                runCatching { reader.disableReaderMode(host) }
            }
        }
        fun cancel() {
            task?.cancel()
            stopReader()
        }
        val dialog = MaterialAlertDialogBuilder(host)
            .setTitle(if (message == null) R.string.nfc_scan else R.string.nfc_write)
            .setMessage(if (message == null) R.string.nfc_scan_wait else R.string.nfc_write_wait)
            .setNegativeButton(android.R.string.cancel) { _, _ -> cancel() }
            .setPositiveButton(R.string.nfc_replace, null).show()
        dialog.setOnCancelListener { cancel() }
        dialog.getButton(DialogInterface.BUTTON_POSITIVE).visibility = View.GONE
        val guard = object : DefaultLifecycleObserver {
            override fun onPause(owner: LifecycleOwner) {
                cancel()
                dialog.dismiss()
            }
        }
        host.lifecycle.addObserver(guard)
        dialog.inControls(host) {
            host.lifecycle.removeObserver(guard)
            cancel()
        }
        task = host.lifecycleScope.launch {
            val result = try {
                withTimeoutOrNull(60_000) {
                    val tag = discover()
                    check(active() && dialog.isShowing)
                    if (message == null) scan(tag, dialog) else write(tag, dialog, message)
                } ?: R.string.nfc_timeout
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                R.string.nfc_failure
            } finally {
                stopReader()
            }
            if (active() && dialog.isShowing) host.note(result)
            dialog.dismiss()
        }
    }

    private suspend fun discover(): Tag = suspendCancellableCoroutine { request ->
        val first = AtomicBoolean(true)
        val flags = NfcAdapter.FLAG_READER_NFC_A or NfcAdapter.FLAG_READER_NFC_B or
            NfcAdapter.FLAG_READER_NFC_F or NfcAdapter.FLAG_READER_NFC_V
        reader.enableReaderMode(host, { tag ->
            if (first.compareAndSet(true, false)) request.resume(tag)
        }, flags, null)
    }

    private suspend fun scan(tag: Tag, dialog: AlertDialog): Int {
        val id = withContext(Dispatchers.IO) {
            Ndef.get(tag)?.use { it.connect(); HomeTag.read(it.ndefMessage) }
        } ?: return R.string.nfc_not_valid
        check(active() && dialog.isShowing)
        dialog.setMessage(host.getString(R.string.nfc_sending))
        return if (sendTag(host, home, id)) R.string.nfc_sent else R.string.nfc_not_sent
    }

    private suspend fun confirm(dialog: AlertDialog, format: Boolean) {
        check(active() && dialog.isShowing)
        dialog.setMessage(host.getString(if (format) R.string.nfc_format else R.string.nfc_overwrite))
        suspendCancellableCoroutine { consent ->
            dialog.getButton(DialogInterface.BUTTON_POSITIVE).apply {
                setText(if (format) R.string.nfc_format_yes else R.string.nfc_replace)
                setOnClickListener {
                    setOnClickListener(null)
                    visibility = View.GONE
                    consent.resume(Unit)
                }
                visibility = View.VISIBLE
            }
        }
    }

    private suspend fun write(tag: Tag, dialog: AlertDialog, message: NdefMessage): Int {
        val ndef = Ndef.get(tag)
        val format = if (ndef == null) NdefFormatable.get(tag) ?: return R.string.nfc_not_writable else null
        if (ndef != null && !HomeTag.canWrite(message, ndef.isWritable, ndef.maxSize)) return R.string.nfc_not_writable
        val original = withContext(Dispatchers.IO) { ndef?.use { it.connect(); it.ndefMessage } }
        if (format != null || original != null) confirm(dialog, format != null)
        check(active() && dialog.isShowing)
        dialog.setMessage(host.getString(R.string.nfc_writing))
        withContext(Dispatchers.IO) {
            // Reopen the same discovered tag and reject changes made while waiting for consent.
            if (format != null) format.use {
                it.connect()
                ensureActive()
                check(registered())
                it.format(message)
            } else checkNotNull(ndef).use {
                it.connect()
                check(it.ndefMessage == original && HomeTag.canWrite(message, it.isWritable, it.maxSize))
                ensureActive()
                check(registered())
                it.writeNdefMessage(message)
                check(it.ndefMessage == message)
            }
        }
        return R.string.nfc_written
    }
}
