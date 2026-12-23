package com.smartqasa.view

import android.content.Context
import com.smartqasa.view.mobile.TrackingState

/** Tablet editions have no Play services dependency or automatic tracking. */
internal object PersonalLocation {
    fun configure(state: TrackingState) = Unit
    fun remove(context: Context) = Unit
    fun paired(context: Context) = emptyMap<String, String>()
}
