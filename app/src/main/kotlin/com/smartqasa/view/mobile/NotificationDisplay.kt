package com.smartqasa.view.mobile

import android.app.Notification
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.Icon
import android.text.Html
import android.text.SpannedString
import java.io.IOException
import java.util.Properties
import java.util.zip.GZIPInputStream
import kotlin.math.roundToInt
import org.json.JSONObject

/** Companion display options. Command handling and navigation stay outside this renderer. */
internal object NotificationDisplay {
    private val tag = Regex("""</?(?:b|strong|em|i|u|s|strike|del|br|p)\s*/?>|</span>|<span\s+style\s*=\s*["']color:\s*(?:#[a-f0-9]{6}|[a-z]{1,20})\s*;?["']\s*>""", RegexOption.IGNORE_CASE)

    fun body(text: String, formatted: Boolean): CharSequence {
        if (!formatted || '<' !in text) return text
        // Only pass display markup to Android. No image, link or arbitrary style spans.
        val tags = tag.findAll(text).take(129).count()
        if (tags !in 1..128 || '<' in tag.replace(text, "")) return text
        val styled = Html.fromHtml(text, Html.FROM_HTML_MODE_COMPACT)
        return if (styled.isBlank()) text else SpannedString(styled)
    }

    fun apply(builder: Notification.Builder, data: JSONObject, now: Long = System.currentTimeMillis()) {
        val timer = data.optBoolean("chronometer")
        if (data.has("when") || timer) {
            val time = if (!data.has("when")) now else {
                val seconds = data.getLong("when")
                if (data.optBoolean("when_relative")) {
                    require(seconds in -2_419_200L..2_419_200L)
                    now + seconds * 1000
                } else {
                    require(seconds in 0L..253_402_300_799L)
                    seconds * 1000
                }
            }
            builder.setWhen(time).setShowWhen(true)
            if (timer) builder.setUsesChronometer(true).setChronometerCountDown(time > now)
        }
        if (data.has("progress") || data.optBoolean("progress_indeterminate")) {
            val progress = data.optInt("progress", 0)
            val max = data.optInt("progress_max", 1)
            require(max > 0 && progress in -1..max)
            if (progress == -1) builder.setProgress(0, 0, false)
            else builder.setProgress(max, progress, data.optBoolean("progress_indeterminate"))
        }
    }

    // The font and name table are local, and only loaded for alerts that request MDI.
    private class Icons(context: Context) {
        val font: Typeface = Typeface.createFromAsset(context.assets, "mdi/icons.ttf")
        val names = Properties().apply {
            context.assets.open("mdi/names.bin").use { stream ->
                GZIPInputStream(stream).use { load(it) }
            }
        }
    }
    private var icons: Icons? = null

    fun smallIcon(context: Context, name: String): Icon? {
        if (!name.startsWith("mdi:") || name.length !in 5..128) return null
        return try {
            val set = icons ?: Icons(context).also { icons = it }
            val code = set.names.getProperty(name.substring(4))?.toIntOrNull(16) ?: return null
            val glyph = String(Character.toChars(code))
            val size = (24 * context.resources.displayMetrics.density).roundToInt().coerceIn(24, 144)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                typeface = set.font
                textSize = size.toFloat()
            }
            val bounds = Rect()
            paint.getTextBounds(glyph, 0, glyph.length, bounds)
            val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            Canvas(bitmap).drawText(glyph, size / 2f - bounds.exactCenterX(),
                size / 2f - bounds.exactCenterY(), paint)
            Icon.createWithBitmap(bitmap)
        } catch (_: IOException) {
            null
        } catch (_: RuntimeException) {
            null
        }
    }
}
