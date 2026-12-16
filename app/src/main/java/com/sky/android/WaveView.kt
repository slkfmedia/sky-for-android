package com.sky.android

import android.animation.ArgbEvaluator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.os.SystemClock
import android.view.View
import kotlin.math.abs
import kotlin.math.sin

/**
 * The bubble: a small, see-through voice wave that blends in with the screen.
 * Resting: five faint short bars. Listening or working: the bars move in a wave.
 * Turned off: one faint flat line.
 */
class WaveView(ctx: Context) : View(ctx) {

    var busy = false
        set(v) { field = v; invalidate() }
    var asleep = false
        set(v) { field = v; invalidate() }
    /** Paused during a phone or voice call. */
    var paused = false
        set(v) { field = v; invalidate() }

    private var flashColor = 0
    private var flashUntil = 0L
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val eval = ArgbEvaluator()
    private val d = resources.displayMetrics.density
    private val rect = RectF()

    fun flash(color: Int) {
        flashColor = color
        flashUntil = SystemClock.uptimeMillis() + 2500
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension((52 * d).toInt(), (24 * d).toInt())
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val now = SystemClock.uptimeMillis()
        val flashing = now < flashUntil

        // a barely-there backing so it shows on light and dark screens
        paint.color = Color.argb(if (busy) 90 else 45, 0, 0, 0)
        rect.set(0f, 0f, w, h)
        canvas.drawRoundRect(rect, h / 2, h / 2, paint)

        val bars = 5
        val barW = 3f * d
        val gap = 4f * d
        val total = bars * barW + (bars - 1) * gap
        var x = (w - total) / 2
        val cy = h / 2
        val t = now / 1000.0
        for (i in 0 until bars) {
            val level = when {
                asleep || paused -> 0.08f
                busy -> (0.35 + 0.65 * abs(sin(t * 5.0 + i * 0.9))).toFloat()
                flashing -> (0.45 + 0.4 * abs(sin(t * 6.0 + i))).toFloat()
                else -> floatArrayOf(0.25f, 0.45f, 0.6f, 0.45f, 0.25f)[i]
            }
            val half = (h * 0.38f * level).coerceAtLeast(barW / 2)
            paint.color = when {
                asleep || paused -> Color.argb(60, 255, 255, 255)
                busy -> eval.evaluate(i / (bars - 1f), C.A, C.B) as Int
                flashing -> flashColor
                else -> Color.argb(120, 255, 255, 255)
            }
            rect.set(x, cy - half, x + barW, cy + half)
            canvas.drawRoundRect(rect, barW / 2, barW / 2, paint)
            x += barW + gap
        }
        if (busy) postInvalidateOnAnimation()
        else if (flashing) postInvalidateDelayed(40)
    }
}
