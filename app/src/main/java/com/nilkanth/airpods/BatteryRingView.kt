package com.nilkanth.airpods

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import android.view.animation.DecelerateInterpolator

/**
 * iOS-style circular battery ring with smooth rounded caps and dynamic color thresholds.
 */
class BatteryRingView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private var level: Int = -1
    private var animatedSweep: Float = 0f
    private var animator: ValueAnimator? = null

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.argb(45, 142, 142, 147)
    }

    private val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = COLOR_GREEN
    }

    private val rect = RectF()
    private val density = resources.displayMetrics.density
    private var strokePx = 4.5f * density

    fun setStrokeDp(dp: Float) {
        strokePx = dp * density
        trackPaint.strokeWidth = strokePx
        arcPaint.strokeWidth = strokePx
        invalidate()
    }

    fun setTrackColor(color: Int) {
        trackPaint.color = color
        invalidate()
    }

    fun setBattery(percent: Int, animate: Boolean = true) {
        val clamped = if (percent < 0) -1 else percent.coerceIn(0, 100)
        if (clamped == level && animator == null) return
        level = clamped

        arcPaint.color = when {
            clamped < 0 -> Color.TRANSPARENT
            clamped < 15 -> COLOR_RED
            clamped < 25 -> COLOR_ORANGE
            else -> COLOR_GREEN
        }

        val targetSweep = if (clamped < 0) 0f else (clamped / 100f) * 360f
        animator?.cancel()
        if (animate && isAttachedToWindow) {
            animator = ValueAnimator.ofFloat(animatedSweep, targetSweep).apply {
                duration = 380L
                interpolator = DecelerateInterpolator()
                addUpdateListener {
                    animatedSweep = it.animatedValue as Float
                    invalidate()
                }
                start()
            }
        } else {
            animatedSweep = targetSweep
            invalidate()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        trackPaint.strokeWidth = strokePx
        arcPaint.strokeWidth = strokePx

        val pad = strokePx / 2f + 2f
        val size = minOf(width, height).toFloat()
        val left = (width - size) / 2f + pad
        val top = (height - size) / 2f + pad
        val right = left + size - pad * 2f
        val bottom = top + size - pad * 2f
        rect.set(left, top, right, bottom)

        canvas.drawOval(rect, trackPaint)
        if (animatedSweep > 0.5f) {
            canvas.drawArc(rect, -90f, animatedSweep, false, arcPaint)
        }
    }

    companion object {
        private val COLOR_GREEN = Color.rgb(52, 199, 89)
        private val COLOR_ORANGE = Color.rgb(255, 149, 0)
        private val COLOR_RED = Color.rgb(255, 59, 48)
    }
}
