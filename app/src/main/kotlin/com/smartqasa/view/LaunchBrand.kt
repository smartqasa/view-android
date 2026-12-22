package com.smartqasa.view

import android.animation.ValueAnimator
import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.view.View
import android.view.ViewGroup
import android.view.animation.LinearInterpolator
import androidx.appcompat.content.res.AppCompatResources
import androidx.core.animation.doOnEnd
import androidx.core.graphics.PathParser
import androidx.core.graphics.withSave
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat.Type
import androidx.core.view.doOnPreDraw
import kotlin.math.min

/** A skippable overlay. Setup or the dashboard starts immediately underneath it. */
fun Activity.showLaunchBrand() {
    if (!ValueAnimator.areAnimatorsEnabled()) return
    val content = findViewById<ViewGroup>(android.R.id.content)
    // Launching Home or resuming after an APK replacement may have no platform splash.
    // Start on our own first draw and bound the overlay even if animation callbacks stop.
    val brand = LaunchBrand(this)
    content.addView(brand)
    brand.doOnPreDraw {
        if (isFinishing || isDestroyed || !ValueAnimator.areAnimatorsEnabled()) brand.finish()
        else brand.play()
    }
    brand.postDelayed(brand.timeout, 2_000)
}

fun Activity.dismissLaunchBrand() {
    findViewById<LaunchBrand>(R.id.launch_brand)?.finish()
}

private class LaunchBrand(context: Context) : View(context) {
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = context.getColor(R.color.ink) }
    private val bronze = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = context.getColor(R.color.accent) }
    private val wordmark = requireNotNull(AppCompatResources.getDrawable(context, R.drawable.smartqasa))
    private var frame = 0f
    private var animator: ValueAnimator? = null
    val timeout = Runnable { finish() }

    // Letterforms in a 252 × 100 coordinate system, independently hinged for the reveal.
    private val v = letter(
        "M0,17 C10,4 25,5 31,21 L49,79 L77,22 C80,15 79,12 72,11 L72.8,8 " +
            "H95 L94,11 C89,12 86,16 82,24 L46,94 H41 L19,25 C16,15 11,12 2,20 Z"
    )
    private val i = letter(
        "M91,48 Q99,37 106,38 C113,38 113,44 111,51 L102,81 " +
            "Q99,94 114,79 L116,81 Q108,94 99,94 Q88,94 92,80 L101,49 " +
            "Q104,39 93,51 Z M107,20 A6.3,6.3 0,1 1,119.6,20 A6.3,6.3 0,1 1,107,20 Z"
    )
    private val e = letter(
        "M161,79 C147,99 120,101 120,77 C120,58 137,38 155,38 " +
            "C173,38 173,63 131,70 C128,91 144,94 158.5,77 Z " +
            "M132,66 C154,62 164,42 154,42 Q140,42 132,66 Z"
    )
    private val w = letter(
        "M171,49 Q178,38 186,38 C201,38 180,76 188,85 C194,92 205,77 211,51 " +
            "L214,40 L224,38 L215,75 C211,98 234,87 241,57 " +
            "C243,49 231,48 237,41 C243,34 251,40 249,51 " +
            "C245,82 214,111 205,82 L205,79 C196,97 174,102 176,78 " +
            "L181,49 Q184,39 173,51 Z"
    )

    init {
        id = R.id.launch_brand
        setBackgroundColor(context.getColor(R.color.canvas))
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        setOnClickListener { finish() }
    }

    private fun letter(data: String) = PathParser.createPathFromPathData(data).apply {
        fillType = Path.FillType.EVEN_ODD
    }

    fun finish() {
        (parent as? ViewGroup)?.removeView(this)
    }

    fun play() {
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = if (Product.kiosk) 1_270L else 1_020L
            interpolator = LinearInterpolator()
            addUpdateListener {
                frame = it.animatedValue as Float
                alpha = 1f - ease(0.87f, 1f)
                invalidate()
            }
            doOnEnd { finish() }
            start()
        }
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(timeout)
        animator?.removeAllListeners()
        animator?.cancel()
        animator = null
        super.onDetachedFromWindow()
    }

    private fun ease(start: Float, end: Float): Float {
        val t = ((frame - start) / (end - start)).coerceIn(0f, 1f)
        return t * t * (3 - 2 * t)
    }

    override fun onDraw(canvas: Canvas) {
        val density = resources.displayMetrics.density
        val insets = ViewCompat.getRootWindowInsets(this)?.getInsetsIgnoringVisibility(Type.systemBars() or Type.displayCutout())
        val bottom = height - (insets?.bottom ?: 0)
        val brandWidth = min(136 * density, width * 0.38f).toInt()
        val base = bottom - min(48 * density, height * 0.08f).toInt()
        val left = (width - brandWidth) / 2
        wordmark.setBounds(left, base - brandWidth * 92 / 364, left + brandWidth, base)
        wordmark.draw(canvas)

        val size = min(198 * density, min(width * 0.54f, height * 0.60f)) / 252
        val zoom = 0.17f + 0.83f * ease(0f, 0.34f)
        val offset = 79f * (1f - ease(0.34f, 0.78f))
        canvas.withSave {
            translate(width / 2f, height / 2f)
            scale(size, size)
            translate(-126f + offset, -51f)
            if (frame > 0.34f) {
                roll(w, 0.55f, 0.81f, 170f, 211f)
                roll(e, 0.445f, 0.70f, 118f, 144f)
                roll(i, 0.34f, 0.59f, 82f, 103f)
            }
            scale(zoom, zoom, 47f, 51f)
            drawPath(v, bronze)
        }
    }

    private fun Canvas.roll(path: Path, start: Float, end: Float, edge: Float, pivot: Float) {
        val progress = ease(start, end)
        if (progress == 0f) return
        withSave {
            clipRect(edge, -20f, 275f, 125f)
            translate(-(pivot - 39f) * (1 - progress), 0f)
            rotate(-26f * (1 - progress), pivot, 70f)
            drawPath(path, ink)
        }
    }
}
