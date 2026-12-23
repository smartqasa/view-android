package com.smartqasa.view

import android.content.Context
import androidx.appcompat.app.AppCompatActivity

/** Tablet builds never link to personal services or request personal sensor permissions. */
@Suppress("UNUSED_PARAMETER")
internal class ExtraPhoneSensors(activity: AppCompatActivity) {
    fun request(key: String, done: (Boolean) -> Unit) = done(false)
    fun hint(group: String) = 0
    companion object {
        val groups = emptyMap<String, Map<String, String>>()
        val keys = emptySet<String>()
        fun backgroundAllowed(context: Context, key: String) = false
        suspend fun background(context: Context, home: Configuration, selected: Set<String>) = emptyMap<String, Any>()
        suspend fun permitted(context: Context, selected: Set<String>) = emptySet<String>()
    }
}

@Suppress("UNUSED_PARAMETER")
internal class PhoneSession(activity: AppCompatActivity) {
    fun close() = Unit
    suspend fun read(home: Configuration, secure: Boolean) = emptyMap<String, Any?>()
}
