package com.smartqasa.view.browser

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.format.DateFormat
import android.util.AttributeSet
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextClock
import android.widget.TextView
import com.google.android.material.button.MaterialButton
import com.smartqasa.view.R
import kotlin.math.roundToInt

/** All resources here are local. The settings action goes through the usual Kiosk PIN gate. */
internal class OfflinePanel(context: Context, attrs: AttributeSet) : ScrollView(context, attrs) {
    var retry: () -> Unit = {}
    var settings: () -> Unit = {}
    private val density = resources.displayMetrics.density
    private fun dp(value: Int) = (value * density).roundToInt()
    private val size = resources.configuration
    private val split = size.screenWidthDp >= 680 && size.screenWidthDp > size.screenHeightDp
    private val large = size.smallestScreenWidthDp >= 600
    private val compact = size.screenHeightDp < 620
    private val ink = 0xfff2efe9.toInt()
    private val muted = 0xffc1bdb6.toInt()
    private val gold = 0xffd0b27c.toInt()

    private val status = TextView(context)
    private val button = MaterialButton(context)

    private fun stack() = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
    }

    private fun LinearLayout.place(child: View, gap: Int, width: Int = -2, height: Int = -2) {
        addView(child, LinearLayout.LayoutParams(width, height).also { it.topMargin = dp(gap) })
    }

    init {
        isFillViewport = true
        isClickable = true
        isVerticalScrollBarEnabled = false
        background = GradientDrawable(GradientDrawable.Orientation.TL_BR,
            intArrayOf(0xff262420.toInt(), 0xff171716.toInt(), 0xff101111.toInt()))
        val panel = stack().apply {
            if (split) orientation = LinearLayout.HORIZONTAL
            val margin = dp(if (compact) 12 else 24)
            setPadding(dp(18), margin, dp(18), margin)
        }
        addView(panel, -1, -2)
        val time = stack()
        val actions = stack()
        if (split) {
            val width = minOf(dp(446), (resources.displayMetrics.widthPixels - dp(52)) / 2)
            panel.place(time, 0, width)
            panel.place(View(context).apply { setBackgroundColor(0xff48443e.toInt()) },
                0, dp(1), dp(if (compact) 168 else 204))
            panel.place(actions, 0, width)
        } else {
            panel.place(time, 0, -1)
            panel.place(actions, if (compact) 24 else if (large) 72 else 52, -1)
        }

        time.place(ImageView(context).apply {
            setImageResource(R.drawable.smartqasa)
            setColorFilter(gold)
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }, 0, dp(if (large) 150 else 120), dp(if (large) 40 else 32))
        val locale = size.locales[0]
        time.place(TextClock(context).apply {
            format12Hour = DateFormat.getBestDateTimePattern(locale, "hm")
            format24Hour = DateFormat.getBestDateTimePattern(locale, "Hm")
            textSize = if (large) 80f else 62f
            setTextColor(ink)
            gravity = Gravity.CENTER
            typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
            includeFontPadding = false
            setAutoSizeTextTypeUniformWithConfiguration(24, if (large) 80 else 62, 2,
                android.util.TypedValue.COMPLEX_UNIT_SP)
            maxLines = 1
        }, if (compact) 14 else 28, -1, dp(if (large) 106 else 82))
        time.place(TextClock(context).apply {
            format12Hour = DateFormat.getBestDateTimePattern(locale, "EEEEMMMMd")
            format24Hour = format12Hour
            gravity = Gravity.CENTER
            setTextColor(muted)
            textSize = if (large) 21f else 17f
        }, 2, -1)

        actions.place(ImageView(context).apply {
            setImageResource(R.drawable.ic_home_offline)
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }, 0, dp(36), dp(36))
        actions.place(TextView(context).apply {
            setText(R.string.home_offline)
            gravity = Gravity.CENTER
            setTextColor(ink)
            textSize = if (large) 25f else 21f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
        }, if (compact) 10 else 16)
        actions.place(status.apply {
            id = R.id.offlineStatus
            gravity = Gravity.CENTER
            setTextColor(muted)
            textSize = if (large) 17f else 15f
        }, 6)
        actions.place(button.apply {
            id = R.id.offlineRetry
            setText(R.string.retry_home)
            setIconResource(R.drawable.ic_refresh)
            iconTint = ColorStateList.valueOf(0xff221e18.toInt())
            iconGravity = MaterialButton.ICON_GRAVITY_TEXT_START
            backgroundTintList = ColorStateList.valueOf(gold)
            setTextColor(0xff221e18.toInt())
            minWidth = dp(164)
            minHeight = dp(56)
            setOnClickListener { retry() }
        }, if (compact) 12 else 24)
        actions.place(MaterialButton(context).apply {
            backgroundTintList = ColorStateList.valueOf(android.graphics.Color.TRANSPARENT)
            id = R.id.offlineSettings
            setText(R.string.settings)
            setTextColor(gold)
            minHeight = dp(48)
            setOnClickListener { settings() }
        }, 4)
    }

    fun connecting(busy: Boolean) {
        button.isEnabled = !busy
        button.alpha = if (busy) 0.6f else 1f
        status.setText(if (busy) R.string.reconnecting_home else R.string.retry_automatic)
    }
}
