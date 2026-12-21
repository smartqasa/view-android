package com.smartqasa.view

import android.content.Context
import android.graphics.Rect
import android.os.Build
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.widget.LinearLayout
import kotlin.math.abs
import kotlin.math.roundToInt

/** Only the dashboard owns this gesture. Keep ordinary edge taps and vertical scrolls in the WebView. */
class SettingsSwipeLayout(context: Context, attrs: AttributeSet) : LinearLayout(context, attrs) {
    var openSettings: (() -> Unit)? = null
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val density = resources.displayMetrics.density
    private val edge = 24 * density
    private var startX = 0f
    private var startY = 0f
    private var tracking = false
    private var captured = false

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (Build.VERSION.SDK_INT >= 29) {
            // Reserve only the middle of the physical right edge. Back still works above and below.
            val half = minOf((96 * density).roundToInt(), h / 3)
            systemGestureExclusionRects = listOf(Rect(w - edge.roundToInt(), h / 2 - half, w, h / 2 + half))
        }
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                captured = false
                startX = event.x
                startY = event.y
                tracking = openSettings != null && startX >= width - edge &&
                    startY >= paddingTop && startY < height - paddingBottom
            }
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> tracking = false
            MotionEvent.ACTION_MOVE -> if (tracking && !captured) {
                val dx = startX - event.x
                val dy = abs(startY - event.y)
                if (abs(dx) > slop || dy > slop) {
                    if (dx > slop && dx > 1.5f * dy) {
                        // Stop the original touch target before committing the swipe, even if it requested
                        // exclusive touch handling (for example a horizontal dashboard slider).
                        captured = true
                        val cancel = MotionEvent.obtain(event)
                        cancel.action = MotionEvent.ACTION_CANCEL
                        super.dispatchTouchEvent(cancel)
                        cancel.recycle()
                    } else tracking = false
                }
            }
            MotionEvent.ACTION_UP -> if (captured && tracking) {
                val dx = startX - event.x
                if (dx >= 56 * density && dx > 1.5f * abs(startY - event.y)) openSettings?.invoke()
            }
        }
        if (captured) return true
        // A blank area on an offline page may have no child willing to take the first event.
        return super.dispatchTouchEvent(event) || tracking
    }
}
