package com.smartqasa.view

import android.content.Context
import android.graphics.Rect
import android.os.Build
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.widget.LinearLayout
import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import kotlin.math.abs
import kotlin.math.roundToInt

/** The physical right edge opens View. Portal owns its Area handle on the left. */
class SettingsSwipeLayout(context: Context, attrs: AttributeSet) : LinearLayout(context, attrs) {
    var openSettings: (() -> Unit)? = null
    var portal = false
        set(value) {
            if (field == value) return
            field = value
            updateEdges()
        }

    private val dp = resources.displayMetrics.density
    private val edge = 24 * dp
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var startX = 0f
    private var startY = 0f
    private var tracking = false
    private var captured = false

    /** Outside the excluded part of the edge Android can consume the entire swipe. */
    internal fun handleBack(host: ComponentActivity, kiosk: () -> Boolean, onBack: (Boolean) -> Unit) {
        host.onBackPressedDispatcher.addCallback(host, object : OnBackPressedCallback(true) {
            private var edge: Int? = null
            override fun handleOnBackStarted(backEvent: BackEventCompat) { edge = backEvent.swipeEdge }
            override fun handleOnBackCancelled() { edge = null }
            override fun handleOnBackPressed() {
                val from = edge
                edge = null
                // Keep the dedicated Back button shortcut on tablets. An undirected
                // Back on a gesture-navigation device could come from the left.
                val button = from != BackEventCompat.EDGE_LEFT && !hasBackGestures()
                onBack(from == BackEventCompat.EDGE_RIGHT || (kiosk() && button))
            }
        })
    }

    internal fun hasBackGestures(): Boolean {
        val system = ViewCompat.getRootWindowInsets(this)
            ?.getInsetsIgnoringVisibility(WindowInsetsCompat.Type.systemGestures())
        return system != null && (system.left > 0 || system.right > 0)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        updateEdges()
    }

    private fun updateEdges() {
        if (Build.VERSION.SDK_INT < 29 || width == 0 || height == 0) return
        val center = (paddingTop + height - paddingBottom) / 2
        val half = (96 * dp).roundToInt()
        val top = (center - half).coerceAtLeast(0)
        val bottom = (center + half).coerceAtMost(height)
        // Android limits exclusions to 200dp per edge except in immersive mode.
        // Older tablets need raw events across the edge because Back has no direction.
        val full = Product.kiosk && Build.VERSION.SDK_INT < 34
        val regions = buildList {
            add(Rect((width - edge.roundToInt()).coerceAtLeast(0), if (full) 0 else top,
                width, if (full) height else bottom))
            // Keep the handle's drag in the WebView, including ACTION_UP.
            if (portal) add(Rect(0, top, paddingLeft + (44 * dp).roundToInt(), bottom))
        }
        if (systemGestureExclusionRects != regions) systemGestureExclusionRects = regions
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                captured = false
                startX = event.x
                startY = event.y
                tracking = openSettings != null && width > edge && startX >= width - edge &&
                    startX <= width && startY >= paddingTop && startY < height - paddingBottom
            }
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> tracking = false
            MotionEvent.ACTION_MOVE -> if (tracking && !captured) {
                val dx = startX - event.x
                val dy = abs(startY - event.y)
                if (abs(dx) > slop || dy > slop) {
                    if (dx > slop && dx > 1.5f * dy) {
                        // Cancel the original child even if it captured a horizontal slider.
                        captured = true
                        val cancel = MotionEvent.obtain(event)
                        cancel.action = MotionEvent.ACTION_CANCEL
                        try { super.dispatchTouchEvent(cancel) } finally { cancel.recycle() }
                    } else tracking = false
                }
            }
            MotionEvent.ACTION_UP -> if (captured && tracking) {
                tracking = false
                val dx = startX - event.x
                if (dx >= 56 * dp && dx > 1.5f * abs(startY - event.y)) openSettings?.invoke()
            }
        }
        if (captured) return true
        return super.dispatchTouchEvent(event) || tracking
    }
}
