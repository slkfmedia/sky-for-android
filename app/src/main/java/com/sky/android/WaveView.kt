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
    /** Sky is talking out loud. */
    var talking = false
        set(v) { field = v; invalidate() }
    /** KITT-style red voice box instead of the wave. */
    var kitt = true
        set(v) { field = v; requestLayout(); invalidate() }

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
        if (kitt) setMeasuredDimension((48 * d).toInt(), (40 * d).toInt())
        else setMeasuredDimension((52 * d).toInt(), (24 * d).toInt())
    }

    override fun onDraw(canvas: Canvas) {
        if (kitt) { drawKitt(canvas); return }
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

    /** Three columns of red segments, the middle one tallest, pulsing out from the centre. */
    private fun drawKitt(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val now = SystemClock.uptimeMillis()
        val flashing = now < flashUntil
        val active = busy || talking
        paint.color = Color.argb(if (active) 200 else 110, 8, 0, 0)
        rect.set(0f, 0f, w, h)
        canvas.drawRoundRect(rect, 4 * d, 4 * d, paint)
        val t = now / 1000.0
        // how "loud": a lively pulse while talking, a steadier sweep while thinking
        val level = when {
            asleep || paused -> 0.0f
            talking -> (0.35 + 0.65 * abs(sin(t * 9.0) * sin(t * 3.7 + 1.3))).toFloat()
            busy -> (0.3 + 0.5 * abs(sin(t * 4.0))).toFloat()
            flashing -> 0.6f
            else -> 0.15f
        }
        val rows = 9
        val segH = (h - 4 * d) / rows
        val colW = 8f * d
        val gap = 5f * d
        val cx = w / 2
        val lit = if (flashing && !active) flashColor else Color.rgb(255, 30, 20)
        val dim = Color.argb(70, 255, 30, 20)
        for ((col, scale) in listOf(-1 to 0.6f, 0 to 1f, 1 to 0.6f)) {
            val x = cx + col * (colW + gap) - colW / 2
            val on = (rows * level * scale).toInt()
            for (r in 0 until rows) {
                val dist = kotlin.math.abs(r - rows / 2)          // light up from the middle out
                paint.color = if (dist * 2 < on) lit else dim
                val y = 2 * d + r * segH
                rect.set(x, y + segH * 0.18f, x + colW, y + segH * 0.82f)
                canvas.drawRect(rect, paint)
            }
        }
        if (active) postInvalidateOnAnimation() else if (flashing) postInvalidateDelayed(40)
    }
}
