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
 * Lightweight monochrome voice waveform View for the floating orb and bottom voice pill.
 * Renders crisp white rounded vertical bars reacting smoothly to live mic/output audio levels.
 * Stops redrawing automatically when idle or detached to conserve battery.
 */
class VoiceWaveformView(
    context: Context,
    private val barCount: Int = 5,
    private val barColor: Int = Color.WHITE,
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

    private var smoothedLevel: Float = 0f
    private var phase: Float = 0f
    private var isLoopRunning: Boolean = false

    private val frameRunnable = object : Runnable {
        override fun run() {
            if (!isAttachedToWindow) {
                isLoopRunning = false
                return
            }
            val effectiveTarget = when {
                muted -> 0f
                active -> targetLevel.coerceIn(0.14f, 1f)
                else -> 0.08f
            }
            smoothedLevel += (effectiveTarget - smoothedLevel) * 0.24f
            phase += if (active && !muted) 0.19f else 0.06f
            if (phase > (2f * PI).toFloat()) phase -= (2f * PI).toFloat()

            invalidate()
            if (active || smoothedLevel > 0.02f) {
                postDelayed(this, 16L) // ~60fps smooth voice motion
            } else {
                isLoopRunning = false
            }
        }
    }

    fun updateState(level: Float, isActive: Boolean, isMuted: Boolean) {
        targetLevel = level.coerceIn(0f, 1f)
        active = isActive
        muted = isMuted
        if (!isLoopRunning && isAttachedToWindow && (active || targetLevel > 0.01f)) {
            isLoopRunning = true
            post(frameRunnable)
        } else {
            invalidate()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (active && !isLoopRunning) {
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
        val alpha = if (muted) 110 else 255
        paint.alpha = alpha

        for (i in 0 until barCount) {
            val centerFactor = 1f - (kotlin.math.abs(i - (barCount - 1) / 2f) / ((barCount + 1) / 2f))
            val wave = 0.45f + 0.55f * (0.5f + 0.5f * sin(phase + i * 1.15f))
            val amp = if (muted) 0f else (smoothedLevel * wave * (0.55f + 0.45f * centerFactor)).coerceIn(0f, 1f)
            val barH = minBarH + (maxBarH - minBarH) * amp
            val x = startX + i * (barWidth + gap)
            rect.set(x, centerY - barH / 2f, x + barWidth, centerY + barH / 2f)
            val r = barWidth / 2f
            canvas.drawRoundRect(rect, r, r, paint)
        }
    }
}
