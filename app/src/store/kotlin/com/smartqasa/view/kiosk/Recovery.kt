package com.smartqasa.view.kiosk

/** Play builds do not register a boot receiver or schedule managed recovery. */
internal object RecoveryReceiver {
    fun watch(context: android.content.Context, visible: Boolean) = Unit
}
