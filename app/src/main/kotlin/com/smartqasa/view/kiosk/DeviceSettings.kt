package com.smartqasa.view.kiosk

import android.app.Dialog
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isNotEmpty
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.smartqasa.view.R
import kotlin.math.roundToInt

/** A full-page sheet keeps the signed-in dashboard and unsaved phone edits underneath. */
internal class DeviceSettings(
    private val host: AppCompatActivity,
    private val kiosk: Boolean,
    private val rows: DeviceSettings.() -> Unit,
) : Dialog(host, R.style.Theme_View) {
    private fun dp(value: Int) = (value * context.resources.displayMetrics.density).roundToInt()
    private val list = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private lateinit var section: LinearLayout
    private val timeout = Runnable { if (kiosk && hasWindowFocus()) dismiss() }
    private fun hasWindowFocus() = window?.decorView?.hasWindowFocus() == true
    private fun text(size: Float, color: Int, bold: Boolean = false) = TextView(context).apply {
        textSize = size
        setTextColor(context.getColor(color))
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    init {
        val root = LinearLayout(context).apply {
            id = R.id.device_settings_page
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(context.getColor(R.color.canvas))
        }
        val heading = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(22), dp(10), dp(12), dp(6))
            addView(text(23f, R.color.ink, true).apply { setText(R.string.device_controls) },
                LinearLayout.LayoutParams(0, -2, 1f))
            addView(Button(context, null, android.R.attr.borderlessButtonStyle).apply {
                setText(R.string.close)
                setTextColor(context.getColor(R.color.accent))
                isAllCaps = false
                minHeight = dp(48)
                setOnClickListener { dismiss() }
            })
        }
        root.addView(heading, -1, -2)
        list.setPadding(dp(18), 0, dp(18), dp(28))
        val scroll = ScrollView(context).apply {
            isFillViewport = true
            addView(list, -1, -2)
        }
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val edges = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val margin = maxOf(0, (view.width - dp(620)) / 2)
            view.setPadding(edges.left + margin, edges.top, edges.right + margin, edges.bottom)
            insets
        }
        setContentView(root)
        window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        setTitle(R.string.device_controls)
        refresh()
    }

    fun refresh() {
        list.removeAllViews()
        rows()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        list.removeCallbacks(timeout)
        if (hasFocus) {
            refresh()
            if (kiosk) list.postDelayed(timeout, 60_000)
        }
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (kiosk && event.actionMasked == MotionEvent.ACTION_DOWN) {
            list.removeCallbacks(timeout)
            list.postDelayed(timeout, 60_000)
        }
        return super.dispatchTouchEvent(event)
    }

    override fun onStop() {
        list.removeCallbacks(timeout)
        super.onStop()
    }

    fun section(title: Int) {
        list.addView(text(14f, R.color.accent, true).apply {
            setText(title)
            setPadding(dp(6), dp(18), 0, dp(8))
            ViewCompat.setAccessibilityHeading(this, true)
        })
        section = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = dp(17).toFloat()
                setColor(context.getColor(R.color.panel))
            }
        }
        list.addView(section, -1, -2)
    }

    fun row(title: Int, value: String = "", action: () -> Unit) {
        if (section.isNotEmpty()) {
            section.addView(View(context).apply { setBackgroundColor(context.getColor(R.color.line)) },
                LinearLayout.LayoutParams(-1, 1).apply { marginStart = dp(16); marginEnd = dp(16) })
        }
        val item = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(56)
            setPadding(dp(16), dp(10), dp(12), dp(10))
            isFocusable = true
            setBackgroundResource(android.R.drawable.list_selector_background)
            contentDescription = listOf(host.getString(title), value).filter { it.isNotBlank() }.joinToString(", ")
            setOnClickListener { action() }
            addView(text(16f, R.color.ink).apply { setText(title) }, LinearLayout.LayoutParams(0, -2, 1f))
            if (value.isNotBlank()) addView(text(15f, R.color.secondary_text).apply {
                text = value
                maxWidth = dp(120)
                gravity = Gravity.END
            })
            addView(ImageView(context).apply { setImageResource(R.drawable.ic_forward) },
                LinearLayout.LayoutParams(dp(19), dp(19)).apply { marginStart = dp(8) })
        }
        section.addView(item, -1, -2)
    }
}
