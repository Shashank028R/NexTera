package com.sarthi.app.safety

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import kotlin.math.PI
import kotlin.math.sin

/**
 * Lightweight monochrome voice waveform View for the floating bubble header/pill.
 * Stops redrawing automatically when idle, muted, screen off, detached, or reduced-motion is ON.
 */
class VoiceWaveformView(
    context: Context,
    private val barCount: Int = 5,
    private var barColor: Int = Color.WHITE,
) : View(context) {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = barColor
        style = Paint.Style.FILL
    }
    private val rect = RectF()

    @Volatile
    private var targetLevel: Float = 0f

    @Volatile
    private var active: Boolean = false

    @Volatile
    private var muted: Boolean = false

    @Volatile
    private var screenOff: Boolean = false

    @Volatile
    private var reducedMotion: Boolean = false

    private var smoothedLevel: Float = 0f
    private var phase: Float = 0f
    private var isLoopRunning: Boolean = false

    private val frameRunnable = object : Runnable {
        override fun run() {
            if (!isAttachedToWindow) {
                isLoopRunning = false
                return
            }
            val allowMotion = active && !muted && !screenOff && !reducedMotion
            val effectiveTarget = if (allowMotion) targetLevel.coerceIn(0.14f, 1f) else 0f
            smoothedLevel += (effectiveTarget - smoothedLevel) * 0.24f
            phase += if (allowMotion) 0.19f else 0f
            if (phase > (2f * PI).toFloat()) phase -= (2f * PI).toFloat()

            invalidate()
            if (allowMotion || smoothedLevel > 0.02f) {
                postDelayed(this, 16L)
            } else {
                smoothedLevel = 0f
                isLoopRunning = false
            }
        }
    }

    fun setBarColor(color: Int) {
        barColor = color
        paint.color = color
        invalidate()
    }

    fun updateState(
        level: Float,
        isActive: Boolean,
        isMuted: Boolean,
        isScreenOff: Boolean = screenOff,
        isReducedMotion: Boolean = reducedMotion,
    ) {
        targetLevel = level.coerceIn(0f, 1f)
        active = isActive
        muted = isMuted
        screenOff = isScreenOff
        reducedMotion = isReducedMotion
        val allowMotion = active && !muted && !screenOff && !reducedMotion
        if (!isLoopRunning && isAttachedToWindow && allowMotion) {
            isLoopRunning = true
            post(frameRunnable)
        } else {
            if (!allowMotion && isReducedMotion) {
                smoothedLevel = 0f
            }
            invalidate()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (active && !muted && !screenOff && !reducedMotion && !isLoopRunning) {
            isLoopRunning = true
            post(frameRunnable)
        }
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(frameRunnable)
        isLoopRunning = false
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f || barCount <= 0) return

        val totalSlots = barCount * 2f - 1f
        val barWidth = (w * 0.72f / totalSlots).coerceAtLeast(3f)
        val gap = barWidth * 1.0f
        val totalDrawWidth = barCount * barWidth + (barCount - 1) * gap
        val startX = (w - totalDrawWidth) / 2f
        val centerY = h / 2f
        val minBarH = barWidth * 1.25f
        val maxBarH = h * 0.76f
        paint.color = barColor
        paint.alpha = if (muted) 110 else 255

        for (i in 0 until barCount) {
            val centerFactor = 1f - (kotlin.math.abs(i - (barCount - 1) / 2f) / ((barCount + 1) / 2f))
            val wave = 0.45f + 0.55f * (0.5f + 0.5f * sin(phase + i * 1.15f))
            val amp = if (muted || reducedMotion || screenOff) {
                0f
            } else {
                (smoothedLevel * wave * (0.55f + 0.45f * centerFactor)).coerceIn(0f, 1f)
            }
            val barH = minBarH + (maxBarH - minBarH) * amp
            val x = startX + i * (barWidth + gap)
            rect.set(x, centerY - barH / 2f, x + barWidth, centerY + barH / 2f)
            val r = barWidth / 2f
            canvas.drawRoundRect(rect, r, r, paint)
        }
    }
}
