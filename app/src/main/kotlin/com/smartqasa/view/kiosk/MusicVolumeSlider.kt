package com.smartqasa.view.kiosk

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.Build
import android.util.AttributeSet
import android.util.TypedValue
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.accessibility.AccessibilityManager
import android.widget.SeekBar
import androidx.appcompat.widget.AppCompatSeekBar
import androidx.core.graphics.withClip
import com.smartqasa.view.R
import java.text.NumberFormat
import kotlin.math.abs
import kotlin.math.roundToInt

/** Portal Music slider with Android's native range and accessibility actions. */
internal class MusicVolumeSlider(context: Context, attrs: AttributeSet) : AppCompatSeekBar(context, attrs) {
    private val dp = resources.displayMetrics.density
    private val rail = RectF()
    private val numbers = NumberFormat.getIntegerInstance(resources.configuration.locales[0])
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.RIGHT
        textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 11f, resources.displayMetrics)
        fontFeatureSettings = "tnum"
    }
    private val line = context.getColor(R.color.line)
    private val accent = context.getColor(R.color.accent)
    private val ink = context.getColor(R.color.ink)
    private val canvasColor = context.getColor(R.color.canvas)
    private var expansion = 0f
    private var animation: ValueAnimator? = null
    private val rest = Runnable { edit(false) }
    private var pointer = MotionEvent.INVALID_POINTER_ID
    private var startX = 0f
    private var startLevel = 0
    private var preview: Int? = null
    val displayedLevel get() = preview ?: progress
    var editing = false
        private set
    var onDisplayChange: () -> Unit = {}
    var onCommit: (Int) -> Unit = {}

    init {
        // Accessibility services can still use the native SeekBar actions.
        setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, value: Int, fromUser: Boolean) {
                if (fromUser && isEnabled) {
                    edit(true)
                    onCommit(value)
                }
            }
            override fun onStartTrackingTouch(bar: SeekBar) = Unit
            override fun onStopTrackingTouch(bar: SeekBar) = Unit
        })
    }

    private fun edit(active: Boolean) {
        removeCallbacks(rest)
        if (active && pointer == MotionEvent.INVALID_POINTER_ID) {
            val timeout = if (Build.VERSION.SDK_INT >= 29) {
                context.getSystemService(AccessibilityManager::class.java)
                    .getRecommendedTimeoutMillis(1800, AccessibilityManager.FLAG_CONTENT_CONTROLS)
            } else 1800
            postDelayed(rest, timeout.toLong())
        }
        if (editing == active) return
        editing = active
        onDisplayChange()
        animation?.cancel()
        animation = ValueAnimator.ofFloat(expansion, if (active) 1f else 0f).apply {
            duration = 140
            addUpdateListener {
                expansion = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    fun step(direction: Int) {
        if (!isEnabled || pointer != MotionEvent.INVALID_POINTER_ID) return
        edit(true)
        val target = (progress + direction).coerceIn(min, max)
        if (target != progress) onCommit(target)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (!isEnabled) return false
        step(when (keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_DOWN -> -1
            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_UP -> 1
            KeyEvent.KEYCODE_MOVE_HOME -> min - progress
            KeyEvent.KEYCODE_MOVE_END -> max - progress
            else -> return super.onKeyDown(keyCode, event)
        })
        return true
    }

    override fun performClick(): Boolean {
        if (!isEnabled) return false
        super.performClick()
        edit(true)
        return true
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isEnabled && pointer == MotionEvent.INVALID_POINTER_ID) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                pointer = event.getPointerId(0)
                startX = event.x
                startLevel = progress
                edit(true)
            }
            MotionEvent.ACTION_MOVE -> {
                val index = event.findPointerIndex(pointer)
                if (index < 0) return false
                val dx = event.getX(index) - startX
                if (preview == null && abs(dx) < 4 * dp) return true
                parent?.requestDisallowInterceptTouchEvent(true)
                preview = (startLevel + dx / width.coerceAtLeast(1) * (max - min))
                    .roundToInt().coerceIn(min, max)
                onDisplayChange()
                invalidate()
            }
            MotionEvent.ACTION_POINTER_UP -> {
                if (event.getPointerId(event.actionIndex) == pointer) finishDrag(false)
            }
            MotionEvent.ACTION_UP -> if (pointer != MotionEvent.INVALID_POINTER_ID) {
                val tap = preview == null
                finishDrag(isEnabled)
                if (tap && isEnabled) performClick()
            }
            MotionEvent.ACTION_CANCEL -> finishDrag(false)
        }
        return true
    }

    private fun finishDrag(commit: Boolean) {
        parent?.requestDisallowInterceptTouchEvent(false)
        val target = preview
        pointer = MotionEvent.INVALID_POINTER_ID
        preview = null
        edit(commit)
        if (commit && target != null && target != progress) onCommit(target)
        onDisplayChange()
        invalidate()
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(rest)
        animation?.cancel()
        pointer = MotionEvent.INVALID_POINTER_ID
        preview = null
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        val radius = (4f + expansion * 5f) * dp
        val center = height / 2f
        rail.set(0f, center - radius, width.toFloat(), center + radius)
        val fraction = displayedLevel.toFloat() / max.coerceAtLeast(1)
        val number = if (editing) numbers.format((fraction * 100).roundToInt()) else ""
        fun drawTrack(color: Int, textColor: Int) {
            paint.color = color
            canvas.drawRoundRect(rail, radius, radius, paint)
            if (editing) {
                paint.color = textColor
                canvas.drawText(number, width - 8 * dp, center - (paint.ascent() + paint.descent()) / 2, paint)
            }
        }
        drawTrack(line, ink)
        canvas.withClip(0f, 0f, width * fraction, height.toFloat()) {
            drawTrack(accent, canvasColor)
        }
        if (isFocused) {
            paint.color = accent
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 2 * dp
            canvas.drawRoundRect(dp, dp, width - dp, height - dp, 6 * dp, 6 * dp, paint)
            paint.style = Paint.Style.FILL
        }
    }
}
