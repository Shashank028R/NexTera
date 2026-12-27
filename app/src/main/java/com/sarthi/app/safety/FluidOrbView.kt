package com.sarthi.app.safety

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.view.View
import com.sarthi.app.ui.NexTeraVisualState
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Glossy, fluid monochrome orb with layered radial glow reacting to real mic/speaker levels.
 * Distinct visuals for IDLE, LISTENING, THINKING, SPEAKING, ACTING, CONNECTING, and ERROR.
 *
 * Performance:
 * - Zero animation loop while IDLE, screen off, detached, or system reduced-animation is ON.
 * - Adapts cleanly to both dark and light system themes.
 */
class FluidOrbView(
    context: Context,
) : View(context) {

    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val specularPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val starPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val wavePath = Path()
    private val arcRect = RectF()

    @Volatile
    private var visualState: NexTeraVisualState = NexTeraVisualState.IDLE

    @Volatile
    private var targetLevel: Float = 0f

    @Volatile
    private var isMuted: Boolean = false

    @Volatile
    private var isDarkTheme: Boolean = true

    @Volatile
    private var isScreenOff: Boolean = false

    @Volatile
    private var isReducedMotion: Boolean = false

    private var smoothedLevel: Float = 0f
    private var phase: Float = 0f
    private var orbitDeg: Float = 0f
    private var loopRunning: Boolean = false

    private val frameRunnable = object : Runnable {
        override fun run() {
            if (!isAttachedToWindow) {
                loopRunning = false
                return
            }
            val shouldAnimate = OrbAnimationPolicy.shouldAnimate(
                state = visualState,
                isMuted = isMuted,
                isScreenOff = isScreenOff,
                isReducedMotion = isReducedMotion,
            )
            if (!shouldAnimate && smoothedLevel < 0.015f) {
                smoothedLevel = 0f
                invalidate()
                loopRunning = false
                return
            }

            val goalLevel = when {
                !shouldAnimate -> 0f
                visualState == NexTeraVisualState.SPEAKING -> targetLevel.coerceIn(0.20f, 1f)
                visualState == NexTeraVisualState.LISTENING -> targetLevel.coerceIn(0.12f, 1f)
                visualState == NexTeraVisualState.THINKING || visualState == NexTeraVisualState.CONNECTING -> 0.28f
                visualState == NexTeraVisualState.ACTING -> 0.34f
                visualState == NexTeraVisualState.ERROR -> 0.14f
                else -> 0f
            }
            smoothedLevel += (goalLevel - smoothedLevel) * 0.24f
            phase += when (visualState) {
                NexTeraVisualState.SPEAKING -> 0.16f
                NexTeraVisualState.LISTENING -> 0.12f
                NexTeraVisualState.ACTING -> 0.14f
                else -> 0.08f
            }
            if (phase > (2f * PI).toFloat()) phase -= (2f * PI).toFloat()

            orbitDeg = (orbitDeg + when (visualState) {
                NexTeraVisualState.ACTING -> 4.6f
                NexTeraVisualState.THINKING, NexTeraVisualState.CONNECTING -> 2.8f
                else -> 1.2f
            }) % 360f

            invalidate()
            if (shouldAnimate || smoothedLevel > 0.015f) {
                postDelayed(this, 16L)
            } else {
                loopRunning = false
            }
        }
    }

    fun updateState(
        state: NexTeraVisualState,
        level: Float,
        muted: Boolean,
        darkTheme: Boolean,
        screenOff: Boolean,
        reducedMotion: Boolean,
    ) {
        visualState = state
        targetLevel = level.coerceIn(0f, 1f)
        isMuted = muted
        isDarkTheme = darkTheme
        isScreenOff = screenOff
        isReducedMotion = reducedMotion

        val shouldAnimate = OrbAnimationPolicy.shouldAnimate(
            state = visualState,
            isMuted = isMuted,
            isScreenOff = isScreenOff,
            isReducedMotion = isReducedMotion,
        )
        if (shouldAnimate && isAttachedToWindow && !loopRunning) {
            loopRunning = true
            post(frameRunnable)
        } else if (!shouldAnimate && isReducedMotion) {
            smoothedLevel = 0f
            invalidate()
        } else {
            invalidate()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        val shouldAnimate = OrbAnimationPolicy.shouldAnimate(
            state = visualState,
            isMuted = isMuted,
            isScreenOff = isScreenOff,
            isReducedMotion = isReducedMotion,
        )
        if (shouldAnimate && !loopRunning) {
            loopRunning = true
            post(frameRunnable)
        }
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(frameRunnable)
        loopRunning = false
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val cx = w / 2f
        val cy = h / 2f
        val minDim = minOf(w, h)
        val coreR = minDim * (0.31f + smoothedLevel * 0.055f)
        val primaryFg = if (isDarkTheme) Color.WHITE else Color.BLACK
        val coreBg = if (isDarkTheme) Color.parseColor("#BF0A0A0D") else Color.parseColor("#CCF4F4F6")
        val coreMid = if (isDarkTheme) Color.parseColor("#B026262B") else Color.parseColor("#CCE4E4E7")
        val isError = visualState == NexTeraVisualState.ERROR
        val accentIndicator = when {
            isError || isMuted -> Color.parseColor("#EF4444")
            visualState == NexTeraVisualState.LISTENING ||
                visualState == NexTeraVisualState.SPEAKING ||
                visualState == NexTeraVisualState.ACTING -> Color.parseColor("#22C55E")
            else -> primaryFg
        }

        // 1. Subtle layered ambient glow (monochrome white/silver, red only on error)
        val glowAlpha = when (visualState) {
            NexTeraVisualState.SPEAKING -> (0.38f + smoothedLevel * 0.25f).coerceIn(0f, 0.62f)
            NexTeraVisualState.LISTENING -> (0.24f + smoothedLevel * 0.20f).coerceIn(0f, 0.45f)
            NexTeraVisualState.THINKING, NexTeraVisualState.CONNECTING -> 0.22f
            NexTeraVisualState.ACTING -> 0.26f
            NexTeraVisualState.ERROR -> 0.30f
            NexTeraVisualState.IDLE -> 0.12f
        }
        val glowBaseColor = if (isError) Color.parseColor("#EF4444") else primaryFg
        val outerR = minDim * (0.48f + smoothedLevel * 0.04f)
        glowPaint.shader = RadialGradient(
            cx,
            cy,
            outerR,
            intArrayOf(
                withAlpha(glowBaseColor, glowAlpha),
                withAlpha(glowBaseColor, glowAlpha * 0.32f),
                Color.TRANSPARENT,
            ),
            floatArrayOf(0.45f, 0.78f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawCircle(cx, cy, outerR, glowPaint)

        // 2. Fluid organic wobble ring (speaking / listening)
        if (visualState == NexTeraVisualState.SPEAKING ||
            (visualState == NexTeraVisualState.LISTENING && !isMuted)
        ) {
            wavePath.reset()
            val samples = 48
            val baseWaveR = coreR * 1.18f
            val amp = coreR * (0.04f + smoothedLevel * 0.14f)
            for (i in 0..samples) {
                val angle = (i.toFloat() / samples) * (2f * PI).toFloat()
                val wobble = sin(angle * 3f + phase) * 0.6f + cos(angle * 5f - phase * 1.4f) * 0.4f
                val r = baseWaveR + wobble * amp
                val x = cx + cos(angle) * r
                val y = cy + sin(angle) * r
                if (i == 0) wavePath.moveTo(x, y) else wavePath.lineTo(x, y)
            }
            wavePath.close()
            ringPaint.strokeWidth = (minDim * 0.022f).coerceAtLeast(1.8f)
            ringPaint.color = withAlpha(primaryFg, 0.42f + smoothedLevel * 0.38f)
            canvas.drawPath(wavePath, ringPaint)
        }

        // 3. Glossy obsidian/pearl core sphere
        bodyPaint.shader = RadialGradient(
            cx - coreR * 0.28f,
            cy - coreR * 0.28f,
            coreR * 1.45f,
            intArrayOf(coreMid, coreBg, if (isDarkTheme) Color.BLACK else Color.parseColor("#D4D4D8")),
            floatArrayOf(0f, 0.62f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawCircle(cx, cy, coreR, bodyPaint)

        // 4. Crisp rim outline
        ringPaint.strokeWidth = (minDim * 0.022f).coerceAtLeast(1.8f)
        ringPaint.color = if (isError) {
            Color.parseColor("#EF4444")
        } else {
            withAlpha(primaryFg, if (visualState == NexTeraVisualState.IDLE) 0.45f else 0.85f)
        }
        canvas.drawCircle(cx, cy, coreR, ringPaint)

        // 5. Specular glass highlight crescent
        specularPaint.shader = RadialGradient(
            cx - coreR * 0.34f,
            cy - coreR * 0.38f,
            coreR * 0.68f,
            intArrayOf(withAlpha(Color.WHITE, if (isDarkTheme) 0.42f else 0.85f), Color.TRANSPARENT),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawCircle(cx - coreR * 0.18f, cy - coreR * 0.22f, coreR * 0.56f, specularPaint)

        // 6. State-specific orbiting / segmented arc (THINKING, CONNECTING, ACTING)
        if (visualState == NexTeraVisualState.THINKING ||
            visualState == NexTeraVisualState.CONNECTING ||
            visualState == NexTeraVisualState.ACTING
        ) {
            val arcR = coreR * 1.24f
            arcRect.set(cx - arcR, cy - arcR, cx + arcR, cy + arcR)
            ringPaint.strokeWidth = (minDim * 0.032f).coerceAtLeast(2.4f)
            ringPaint.color = withAlpha(primaryFg, 0.88f)
            if (visualState == NexTeraVisualState.ACTING) {
                canvas.drawArc(arcRect, orbitDeg, 90f, false, ringPaint)
                canvas.drawArc(arcRect, orbitDeg + 180f, 90f, false, ringPaint)
            } else {
                canvas.drawArc(arcRect, orbitDeg, 130f, false, ringPaint)
            }
        }

        // 7. Inner minimal NexTera 4-point neural star emblem
        val starOuter = coreR * (0.42f + smoothedLevel * 0.08f)
        val starInner = starOuter * 0.26f
        wavePath.reset()
        wavePath.moveTo(cx, cy - starOuter)
        wavePath.lineTo(cx + starInner, cy - starInner)
        wavePath.lineTo(cx + starOuter, cy)
        wavePath.lineTo(cx + starInner, cy + starInner)
        wavePath.lineTo(cx, cy + starOuter)
        wavePath.lineTo(cx - starInner, cy + starInner)
        wavePath.lineTo(cx - starOuter, cy)
        wavePath.lineTo(cx - starInner, cy - starInner)
        wavePath.close()
        starPaint.color = withAlpha(primaryFg, if (isMuted) 0.5f else 0.96f)
        canvas.drawPath(wavePath, starPaint)

        // 8. Small green/red status indicator dot at bottom-right rim
        val dotR = (minDim * 0.068f).coerceAtLeast(4f)
        val dotX = cx + coreR * 0.72f
        val dotY = cy + coreR * 0.72f
        dotPaint.color = if (isDarkTheme) Color.BLACK else Color.WHITE
        canvas.drawCircle(dotX, dotY, dotR + 2f, dotPaint)
        dotPaint.color = accentIndicator
        canvas.drawCircle(dotX, dotY, dotR, dotPaint)
    }

    private fun withAlpha(color: Int, alpha: Float): Int {
        val a = (alpha.coerceIn(0f, 1f) * 255f).toInt()
        return Color.argb(a, Color.red(color), Color.green(color), Color.blue(color))
    }
}
