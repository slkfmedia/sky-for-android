package com.sky.android

import android.animation.ArgbEvaluator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.SystemClock
import android.view.View
import kotlin.math.min
import kotlin.math.sin

/** The little glowing light. Pulses purple/blue while Sky works, flashes green or red when done. */
class OrbView(ctx: Context, private val sizeDp: Int, private val withBackground: Boolean) : View(ctx) {

    var busy = false
        set(v) {
            field = v
            invalidate()
        }

    private var flashColor = 0
    private var flashUntil = 0L
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val eval = ArgbEvaluator()
    private val density = resources.displayMetrics.density

    fun flash(color: Int) {
        flashColor = color
        flashUntil = SystemClock.uptimeMillis() + 4000
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val s = (sizeDp * density).toInt()
        setMeasuredDimension(s, s)
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val r = min(width, height) / 2f
        if (withBackground) {
            paint.style = Paint.Style.FILL
            paint.color = C.PILL
            canvas.drawCircle(cx, cy, r, paint)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = density
            paint.color = C.EDGE
            canvas.drawCircle(cx, cy, r - density / 2, paint)
            paint.style = Paint.Style.FILL
        }
        val now = SystemClock.uptimeMillis()
        if (busy) {
            val ph = ((sin(now / 1000.0 * 4) + 1) / 2).toFloat()
            val col = eval.evaluate(ph, C.A, C.B) as Int
            paint.color = Color.argb(90, Color.red(col), Color.green(col), Color.blue(col))
            canvas.drawCircle(cx, cy, r * (0.62f + 0.22f * ph), paint)
            paint.color = col
            canvas.drawCircle(cx, cy, r * (0.40f + 0.05f * ph), paint)
            postInvalidateOnAnimation()
        } else {
            paint.color = when {
                now < flashUntil -> flashColor
                withBackground -> C.A
                else -> C.IDLE
            }
            canvas.drawCircle(cx, cy, r * 0.40f, paint)
            if (now < flashUntil) postInvalidateDelayed(250)
        }
    }
}
