package com.smartqasa.view.kiosk

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Dialog
import android.graphics.Color
import android.graphics.Typeface
import android.os.Build
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.animation.DecelerateInterpolator
import android.widget.Button
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentDialog
import androidx.activity.addCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.coordinatorlayout.widget.CoordinatorLayout
import androidx.core.graphics.drawable.toDrawable
import androidx.core.view.doOnPreDraw
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isNotEmpty
import androidx.core.view.isVisible
import androidx.core.view.doOnAttach
import androidx.core.view.doOnDetach
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.sidesheet.SideSheetBehavior
import com.google.android.material.sidesheet.SideSheetCallback
import com.smartqasa.view.BuildConfig
import com.smartqasa.view.R
import kotlin.math.roundToInt

internal const val SETTINGS_TIMEOUT_MS = 5 * 60_000L

// The drawer and its prompts have separate windows. Scope their shared session
// to this activity, including when two tablet displays are active.
internal val AppCompatActivity.kioskDrawer: DeviceSettings?
    get() = window.decorView.getTag(R.id.device_settings_page) as? DeviceSettings

/** The entire modal window, including the drawer, is created only after authorization. */
internal class DeviceSettings(
    private val host: AppCompatActivity,
    private val kiosk: Boolean,
    private val rows: DeviceSettings.() -> Unit,
) : ComponentDialog(host, R.style.Theme_View) {
    private fun dp(value: Int) = (value * context.resources.displayMetrics.density).roundToInt()
    private val list = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val scroll = ScrollView(context).apply { isFillViewport = true }
    private val heading = text(22f, R.color.ink, true).apply {
        maxLines = 2
        ellipsize = android.text.TextUtils.TruncateAt.END
    }
    private val logo = ImageView(context)
    private val up = ImageButton(context, null, android.R.attr.borderlessButtonStyle)
    private val close = Button(context, null, android.R.attr.borderlessButtonStyle)
    private val sheet = SideSheetBehavior<LinearLayout>()
    private var current: Int? = null
    private var indexScroll = 0
    private class Detail(val title: String, val scroll: Int, val rows: DeviceSettings.() -> Unit,
        val parent: Detail? = null)
    private var detailPage: Detail? = null
    private val prompts = mutableSetOf<Dialog>()
    private val timeout = Runnable { dismiss() }
    private fun text(size: Float, color: Int, bold: Boolean = false) = TextView(context).apply {
        textSize = size
        setTextColor(context.getColor(color))
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    init {
        val root = object : LinearLayout(context) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val available = MeasureSpec.getSize(widthMeasureSpec)
                val gutter = minOf(dp(56), available / 7)
                val width = if (current == null) minOf(dp(352) + paddingRight, available - gutter) else available
                super.onMeasure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), heightMeasureSpec)
            }
        }.apply {
            id = R.id.device_settings_page
            orientation = LinearLayout.VERTICAL
            elevation = dp(12).toFloat()
            isClickable = true
            setBackgroundColor(context.getColor(R.color.canvas))
        }
        val bar = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(6), dp(14), dp(6))
            addView(up.apply {
                id = R.id.settings_back
                setOnClickListener { back() }
            }, dp(48), dp(48))
            addView(logo.apply { setImageResource(R.drawable.ic_roof) }, dp(52), dp(52))
            heading.id = R.id.settings_title
            ViewCompat.setAccessibilityHeading(heading, true)
            addView(heading, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(8) })
            close.setText(R.string.close)
            close.id = R.id.settings_close
            close.setTextColor(context.getColor(R.color.accent))
            close.isAllCaps = false
            close.minHeight = dp(48)
            close.setOnClickListener { hideDrawer() }
            addView(close)
        }
        root.addView(bar, -1, -2)
        scroll.setBackgroundColor(context.getColor(R.color.panel))
        list.setPadding(0, 0, 0, dp(24))
        scroll.addView(list, -1, -2)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        val panel = requireNotNull(window)
        panel.setBackgroundDrawable(Color.TRANSPARENT.toDrawable())
        panel.setWindowAnimations(0)
        panel.setDimAmount(0.42f)
        panel.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND or WindowManager.LayoutParams.FLAG_SECURE)
        WindowCompat.setDecorFitsSystemWindows(panel, false)
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val edges = insets.getInsets(WindowInsetsCompat.Type.systemBars() or
                WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.ime())
            view.setPadding(edges.left, edges.top, edges.right, edges.bottom)
            insets
        }
        root.addOnLayoutChangeListener { view, _, _, _, _, _, _, _, _ ->
            val margin = maxOf(0, (view.width - view.paddingLeft - view.paddingRight - dp(840)) / 2)
            bar.setPadding(margin + dp(4), dp(6), margin + dp(14), dp(6))
            scroll.setPadding(margin, 0, margin, 0)
        }
        val overlay = CoordinatorLayout(context)
        overlay.addView(View(context).apply {
            id = R.id.settings_scrim
            contentDescription = context.getString(R.string.close)
            setOnClickListener { hideDrawer() }
        }, -1, -1)
        // Keep the drawer on the physical right in all layout directions.
        @SuppressLint("RtlHardcoded")
        val physicalRight = Gravity.RIGHT
        overlay.addView(root, CoordinatorLayout.LayoutParams(-1, -1).apply {
            gravity = physicalRight
            behavior = sheet
        })
        sheet.addCallback(object : SideSheetCallback() {
            override fun onSlide(sheet: View, slideOffset: Float) = Unit
            override fun onStateChanged(sheet: View, newState: Int) {
                if (newState == SideSheetBehavior.STATE_HIDDEN) dismiss()
            }
        })
        sheet.expand()
        root.doOnPreDraw {
            if (ValueAnimator.areAnimatorsEnabled()) {
                root.translationX = root.width.toFloat()
                root.animate().translationX(0f).setDuration(240).setInterpolator(DecelerateInterpolator()).start()
            }
        }
        setContentView(overlay)
        panel.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        onBackPressedDispatcher.addCallback { back() }
        refresh()
    }

    private fun hideDrawer() {
        if (!list.isLaidOut || !ValueAnimator.areAnimatorsEnabled()) dismiss() else sheet.hide()
    }

    private val index get() = current == R.string.drawer_settings
    private fun open(title: Int?) {
        detailPage = null
        if (index && title != null) indexScroll = scroll.scrollY
        current = title
        refresh()
        val top = if (index) indexScroll else 0
        scroll.post { if (current == title) scroll.scrollTo(0, top) }
    }

    private fun back() {
        detailPage?.let { detail ->
            detailPage = detail.parent
            refresh()
            scroll.scrollTo(0, detail.scroll)
            return
        }
        when {
            current == null -> hideDrawer()
            index -> open(null)
            else -> open(R.string.drawer_settings)
        }
    }

    fun openSetting(id: Int) {
        open(R.string.drawer_settings)
        if (id != R.id.openSettings) findViewById<View>(id)?.performClick()
    }

    fun refresh() {
        if (kiosk) window?.viewBrightness(host.window.attributes.screenBrightness)
        val title = detailPage?.title ?: context.getString(current ?: R.string.drawer_banner)
        setTitle(title)
        heading.setText(title)
        val drawer = current == null
        logo.isVisible = drawer
        up.isVisible = !drawer
        up.setImageResource(R.drawable.ic_settings_back)
        up.contentDescription = context.getString(R.string.go_back)
        if (drawer) {
            close.text = ""
            close.contentDescription = context.getString(R.string.close)
            close.setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_settings_close, 0, 0, 0)
        } else {
            close.setText(R.string.close)
            close.contentDescription = null
            close.setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0, 0, 0)
        }
        close.minWidth = dp(48)
        close.minimumWidth = dp(48)
        close.setPadding(dp(12), 0, dp(12), 0)
        sheet.isDraggable = current == null
        findViewById<View>(R.id.settings_scrim)?.isVisible = current == null
        list.removeAllViews()
        if (drawer) item(R.string.drawer_settings, "", R.id.openSettings, R.drawable.ic_settings, 0,
            { open(R.string.drawer_settings) })
        (detailPage?.rows ?: rows).invoke(this)
        if (current == null) {
            list.addView(View(context), LinearLayout.LayoutParams(-1, 0, 1f))
            list.addView(text(13f, R.color.secondary_text).apply {
                text = context.getString(R.string.settings_version, context.getString(R.string.app_name), BuildConfig.VERSION_NAME)
                gravity = Gravity.CENTER
                setPadding(0, dp(24), 0, dp(6))
            })
            list.addView(text(13f, R.color.secondary_text).apply {
                id = R.id.device_ip
                gravity = Gravity.CENTER
                setPadding(dp(12), 0, dp(12), dp(6))
                showDeviceIp()
            })
        }
    }

    fun category(title: Int, detail: Int, icon: Int, id: Int, content: DeviceSettings.() -> Unit) {
        if (current == title) content()
        else link(title, detail, icon, id) { open(title) }
    }

    fun link(title: Int, detail: Int, icon: Int, id: Int, action: () -> Unit) {
        if (!index) return
        val state = when (detail) {
            R.string.protection_enabled -> R.string.option_on
            R.string.kiosk_settings_summary -> R.string.option_off
            else -> 0
        }
        val description = if (state == 0) detail else R.string.protection_summary
        item(title, if (state == 0) "" else context.getString(state), id, icon, description, action)
    }

    fun systemSettings(allowed: ((Boolean) -> Unit) -> Unit, drawer: Boolean = false, open: () -> Unit) {
        val here = if (drawer) current == null else index
        if (!here) return
        val start = list.childCount
        lateinit var row: View
        // A refresh or navigation detaches this row, invalidating any outstanding reply.
        fun checkAccess(reply: (Boolean) -> Unit) {
            allowed { granted ->
                if (isShowing && row.parent === list) reply(granted)
            }
        }
        fun showRow(visible: Boolean) {
            // Include the row's divider so hidden actions leave no double line.
            for (i in start..list.indexOfChild(row)) list.getChildAt(i).isVisible = visible
        }
        val title = if (drawer) R.string.drawer_android_settings else R.string.android_settings
        item(title, "", R.id.androidSettings, R.drawable.ic_android_settings,
            if (drawer) 0 else R.string.android_settings_summary, {
                checkAccess { granted ->
                    if (granted) open() else {
                        showRow(false)
                        host.note(R.string.android_settings_unavailable)
                    }
                }
            }, arrow = !drawer)
        row = list.findViewById(R.id.androidSettings)
        showRow(false)
        // The initial drawer is built before the host has attached the unlocked dialog.
        if (isShowing) checkAccess(::showRow)
        else row.post { if (isShowing && row.parent === list) checkAccess(::showRow) }
    }

    fun group(title: Int) {
        if (index) section(title)
    }

    fun drawerAction(title: Int, icon: Int, id: Int, detail: Int = 0, action: () -> Unit) {
        if (current == null) item(title, "", id, icon, detail, action, arrow = false)
    }

    override fun onStart() {
        super.onStart()
        if (!kiosk) return
        host.window.decorView.setTag(R.id.device_settings_page, this)
        resetTimeout()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) refresh()
    }

    private fun resetTimeout() {
        if (!kiosk || host.kioskDrawer !== this) return
        list.removeCallbacks(timeout)
        list.postDelayed(timeout, SETTINGS_TIMEOUT_MS)
    }

    private fun touch(event: MotionEvent) {
        if (event.actionMasked == MotionEvent.ACTION_DOWN || event.actionMasked == MotionEvent.ACTION_UP)
            resetTimeout()
    }

    // Moving focus to a confirmation must not suspend or renew the idle timer.
    // Count input in the prompt just as we do in the settings window.
    fun trackPrompt(prompt: Dialog): () -> Unit {
        prompts.add(prompt)
        val panel = requireNotNull(prompt.window)
        val original = requireNotNull(panel.callback)
        val listener = object : Window.Callback by original {
            override fun dispatchTouchEvent(event: MotionEvent): Boolean {
                touch(event)
                return original.dispatchTouchEvent(event)
            }

            override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                if (event.action == KeyEvent.ACTION_DOWN) resetTimeout()
                return original.dispatchKeyEvent(event)
            }
        }
        panel.callback = listener
        return {
            prompts.remove(prompt)
            if (panel.callback === listener) panel.callback = original
        }
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        touch(event)
        return super.dispatchTouchEvent(event)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) resetTimeout()
        return super.dispatchKeyEvent(event)
    }

    override fun onStop() {
        list.removeCallbacks(timeout)
        if (host.kioskDrawer === this) host.window.decorView.setTag(R.id.device_settings_page, null)
        prompts.toList().forEach { it.dismiss() }
        prompts.clear()
        super.onStop()
    }

    fun section(title: Int, inset: Boolean = false) {
        if (inset && list.isNotEmpty()) {
            list.addView(View(context).apply { setBackgroundColor(context.getColor(R.color.line)) }, -1, 1)
        }
        list.addView(text(14f, R.color.accent, true).apply {
            setText(title)
            setPadding(dp(if (inset) 64 else 20), dp(if (index) 16 else 20), dp(20), dp(8))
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

    fun row(title: Int, value: String = "", id: Int = View.NO_ID, detail: Int = 0, action: () -> Unit) =
        item(title, value, id, 0, detail, action)

    fun detailRow(title: Int, value: String, id: Int, detail: Int, content: DeviceSettings.() -> Unit) {
        row(title, value, id, detail) {
            detailPage = Detail(context.getString(title), scroll.scrollY, content)
            refresh()
            scroll.scrollTo(0, 0)
        }
    }

    fun sensorGroup(name: String, count: String, content: DeviceSettings.() -> Unit) =
        item(0, count, View.NO_ID, 0, 0, {
            detailPage = Detail(name, scroll.scrollY, content, detailPage)
            refresh()
            scroll.scrollTo(0, 0)
        }, labelText = name)

    fun settingRow(name: String, value: String = "", detail: String = "", action: () -> Unit) =
        item(0, value, View.NO_ID, 0, 0, action, description = detail, labelText = name)

    fun sensorSwitch(name: String, selected: Boolean, detail: String, action: () -> Unit) =
        item(0, "", View.NO_ID, 0, 0, action, selected, description = detail, labelText = name)

    fun description(message: Int) {
        list.addView(text(15f, R.color.secondary_text).apply {
            setText(message)
            setPadding(dp(20), dp(16), dp(20), 0)
        })
    }

    fun addressRow(title: Int, address: String, id: Int, action: () -> Unit) =
        item(title, "", id, 0, 0, action, description = address)

    fun serverRow(title: Int, value: String, icon: Int, id: Int = View.NO_ID, action: (() -> Unit)? = null) =
        item(title, "", id, icon, 0, action, arrow = false, description = value, server = true)

    fun serverTitle(name: String) {
        heading.text = name
        setTitle(name)
    }

    fun toggleRow(title: Int, on: Boolean, id: Int = View.NO_ID, detail: Int = 0,
        enabled: Boolean = true, action: () -> Unit) =
        item(title, "", id, 0, detail, action, on, enabled)

    private fun item(title: Int, value: String, viewId: Int, icon: Int, detail: Int, action: (() -> Unit)?,
        checked: Boolean? = null, enabled: Boolean = true, arrow: Boolean = true,
        description: String = if (detail != 0) context.getString(detail) else "",
        labelText: String = context.getString(title), server: Boolean = false) {
        if (!server && list.isNotEmpty() && list.getChildAt(list.childCount - 1).isClickable) {
            list.addView(View(context).apply { setBackgroundColor(context.getColor(R.color.line)) },
                LinearLayout.LayoutParams(-1, 1).apply { marginStart = dp(if (icon == 0) 20 else 64) })
        }
        val item = LinearLayout(context).apply {
            id = viewId
            isEnabled = enabled
            if (!enabled) alpha = 0.55f
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(if (current == null) 64 else 56)
            setPadding(dp(20), dp(12), dp(16), dp(12))
            isFocusable = action != null
            if (action != null) setBackgroundResource(android.R.drawable.list_selector_background)
            contentDescription = listOf(labelText, value, description)
                .filter { it.isNotBlank() }.joinToString(", ")
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            // Remote changes can rebuild the page while a local click is still queued.
            if (action != null) setOnClickListener {
                if (enabled && parent === list && isShowing && visibility == View.VISIBLE) action()
            }
            if (icon != 0) addView(ImageView(context).apply {
                setImageResource(icon)
                setColorFilter(context.getColor(R.color.accent))
            }, LinearLayout.LayoutParams(dp(24), dp(24)).apply { marginEnd = dp(20) })
            val label = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(text(17f, R.color.ink, icon != 0 && !server).apply { text = labelText })
                if (description.isNotEmpty()) addView(text(if (server) 16f else 14f, R.color.secondary_text).apply {
                    text = description
                    setPadding(0, dp(2), 0, 0)
                })
            }
            addView(label, LinearLayout.LayoutParams(0, -2, 1f))
            if (value.isNotBlank()) addView(text(15f, R.color.secondary_text).apply {
                text = value
                maxWidth = dp(128)
                gravity = Gravity.END
            }, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(8) })
            if (checked != null) {
                val switch = MaterialSwitch(context).apply {
                    isChecked = checked
                    isClickable = false
                    isFocusable = false
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }
                addView(switch, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(12) })
                accessibilityDelegate = object : View.AccessibilityDelegate() {
                    override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                        super.onInitializeAccessibilityNodeInfo(host, info)
                        info.className = "android.widget.Switch"
                        info.isCheckable = true
                        if (Build.VERSION.SDK_INT >= 36) {
                            info.setChecked(if (checked) AccessibilityNodeInfo.CHECKED_STATE_TRUE
                                else AccessibilityNodeInfo.CHECKED_STATE_FALSE)
                        } else {
                            @Suppress("DEPRECATION")
                            info.isChecked = checked
                        }
                    }
                }
            } else if (arrow) addView(ImageView(context).apply { setImageResource(R.drawable.ic_forward) },
                LinearLayout.LayoutParams(dp(18), dp(18)).apply { marginStart = dp(10) })
            // The row already announces its label, value, detail and optional switch state.
            for (i in 0 until childCount) getChildAt(i).importantForAccessibility =
                View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }
        list.addView(item, -1, -2)
    }
}
