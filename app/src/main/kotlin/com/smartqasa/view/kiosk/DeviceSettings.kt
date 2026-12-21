package com.smartqasa.view.kiosk

import android.graphics.Typeface
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentDialog
import androidx.activity.addCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isNotEmpty
import androidx.core.view.isVisible
import androidx.core.view.doOnAttach
import androidx.core.view.doOnDetach
import com.smartqasa.view.BuildConfig
import com.smartqasa.view.R
import kotlin.math.roundToInt

/** One full-screen settings session. Back returns to the category list, then to the live dashboard. */
internal class DeviceSettings(
    host: AppCompatActivity,
    private val kiosk: Boolean,
    private val rows: DeviceSettings.() -> Unit,
) : ComponentDialog(host, R.style.Theme_View) {
    private fun dp(value: Int) = (value * context.resources.displayMetrics.density).roundToInt()
    private val list = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val scroll = ScrollView(context).apply { isFillViewport = true }
    private val heading = text(22f, R.color.ink, true)
    private val mode = text(14f, R.color.secondary_text)
    private val close = Button(context, null, android.R.attr.borderlessButtonStyle)
    private var current: Int? = null
    private var indexScroll = 0
    private var hasForm = false
    // Only scheduled for a focused kiosk page. A child prompt cancels it until focus returns.
    private val timeout = Runnable { dismiss() }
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
        val bar = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(6), dp(14), dp(6))
            addView(ImageButton(context, null, android.R.attr.borderlessButtonStyle).apply {
                id = R.id.settings_back
                setImageResource(R.drawable.ic_settings_back)
                contentDescription = context.getString(R.string.go_back)
                setOnClickListener { back() }
            }, dp(48), dp(48))
            heading.id = R.id.settings_title
            ViewCompat.setAccessibilityHeading(heading, true)
            addView(heading, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(8) })
            mode.setText(if (kiosk) R.string.kiosk else R.string.phone)
            addView(mode)
            close.setText(R.string.close)
            close.setTextColor(context.getColor(R.color.accent))
            close.isAllCaps = false
            close.minHeight = dp(48)
            close.setOnClickListener { dismiss() }
            addView(close)
        }
        root.addView(bar, -1, -2)
        scroll.setBackgroundColor(context.getColor(R.color.panel))
        list.setPadding(0, 0, 0, dp(24))
        scroll.addView(list, -1, -2)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        val panel = requireNotNull(window)
        WindowCompat.setDecorFitsSystemWindows(panel, false)
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val edges = insets.getInsets(WindowInsetsCompat.Type.systemBars() or
                WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.ime())
            view.setPadding(edges.left, edges.top, edges.right, edges.bottom)
            insets
        }
        root.addOnLayoutChangeListener { view, _, _, _, _, _, _, _, _ ->
            val inset = maxOf(0, (view.width - view.paddingLeft - view.paddingRight - dp(840)) / 2)
            scroll.setPadding(inset, 0, inset, 0)
            bar.setPadding(inset + dp(4), dp(6), inset + dp(14), dp(6))
        }
        setContentView(root)
        panel.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        panel.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onBackPressedDispatcher.addCallback { back() }
        refresh()
    }

    private fun back() {
        if (current == null) return dismiss()
        current = null
        hasForm = false
        refresh()
        scroll.post { scroll.scrollTo(0, indexScroll) }
    }

    fun refresh() {
        // Permission and confirmation dialogs return focus. Preserve in-progress edits.
        if (hasForm) return
        val title = current ?: R.string.settings
        setTitle(title)
        heading.setText(title)
        mode.isVisible = current == null
        close.isVisible = current != null
        list.removeAllViews()
        rows()
        if (current == null) list.addView(text(13f, R.color.secondary_text).apply {
            text = context.getString(R.string.settings_version, BuildConfig.VERSION_NAME)
            gravity = Gravity.CENTER
            setPadding(0, dp(24), 0, dp(6))
        })
    }

    fun category(title: Int, detail: Int, icon: Int, id: Int, content: DeviceSettings.() -> Unit) {
        if (current == title) content()
        else link(title, detail, icon, id) {
            indexScroll = scroll.scrollY
            current = title
            refresh()
            scroll.scrollTo(0, 0)
        }
    }

    fun link(title: Int, detail: Int, icon: Int, id: Int, action: () -> Unit) {
        if (current == null) item(title, "", id, icon, detail, action)
    }

    fun form(view: View) {
        hasForm = true
        list.addView(view, -1, -2)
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
            setPadding(dp(20), dp(20), dp(20), dp(8))
            ViewCompat.setAccessibilityHeading(this, true)
        })
    }

    fun status(read: () -> String) {
        val field = text(16f, R.color.secondary_text).apply {
            id = R.id.updateStatus
            setPadding(dp(20), dp(16), dp(20), dp(16))
            setBackgroundColor(context.getColor(R.color.canvas))
            text = read()
        }
        val tick = object : Runnable {
            override fun run() {
                val latest = read()
                if (latest != field.text) field.text = latest
                field.postDelayed(this, 750)
            }
        }
        field.doOnAttach {
            field.postDelayed(tick, 750)
            field.doOnDetach { field.removeCallbacks(tick) }
        }
        list.addView(field, -1, -2)
    }

    fun row(title: Int, value: String = "", id: Int = View.NO_ID, action: () -> Unit) =
        item(title, value, id, 0, 0, action)

    private fun item(title: Int, value: String, viewId: Int, icon: Int, detail: Int, action: () -> Unit) {
        if (list.isNotEmpty() && list.getChildAt(list.childCount - 1).isClickable) {
            list.addView(View(context).apply { setBackgroundColor(context.getColor(R.color.line)) },
                LinearLayout.LayoutParams(-1, 1).apply { marginStart = dp(if (icon == 0) 20 else 64) })
        }
        val item = LinearLayout(context).apply {
            id = viewId
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(if (icon == 0) 56 else 72)
            setPadding(dp(20), dp(12), dp(16), dp(12))
            isFocusable = true
            setBackgroundResource(android.R.drawable.list_selector_background)
            contentDescription = listOf(context.getString(title), value,
                if (detail != 0) context.getString(detail) else "").filter { it.isNotBlank() }.joinToString(", ")
            setOnClickListener { action() }
            if (icon != 0) addView(ImageView(context).apply {
                setImageResource(icon)
                setColorFilter(context.getColor(R.color.accent))
            }, LinearLayout.LayoutParams(dp(24), dp(24)).apply { marginEnd = dp(20) })
            val label = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(text(17f, R.color.ink, icon != 0).apply { setText(title) })
                if (detail != 0) addView(text(14f, R.color.secondary_text).apply {
                    setText(detail)
                    setPadding(0, dp(2), 0, 0)
                })
            }
            addView(label, LinearLayout.LayoutParams(0, -2, 1f))
            if (value.isNotBlank()) addView(text(15f, R.color.secondary_text).apply {
                text = value
                maxWidth = dp(128)
                gravity = Gravity.END
            }, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(8) })
            addView(ImageView(context).apply { setImageResource(R.drawable.ic_forward) },
                LinearLayout.LayoutParams(dp(18), dp(18)).apply { marginStart = dp(10) })
        }
        list.addView(item, -1, -2)
    }
}
