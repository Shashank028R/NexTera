package com.sarthi.app.ui

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.input.pointer.pointerInput
import android.provider.Settings
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.random.Random

private data class AmbientParticle(
    val baseX: Float,
    val baseY: Float,
    val speedX: Float,
    val speedY: Float,
    val phase: Float,
    val ampX: Float,
    val ampY: Float,
    val radiusDp: Float,
    val baseAlpha: Float,
)

/**
 * Pure black background with subtle monochrome drifting particles,
 * ultra-faint white hairlines, and a delicate tap ripple.
 */
@Composable
fun NexTeraParticleBackground(
    modifier: Modifier = Modifier,
    intensity: Float = 1f,
    content: @Composable BoxScope.() -> Unit,
) {
    val particles = remember {
        val rng = Random(42)
        List(28) {
            AmbientParticle(
                baseX = rng.nextFloat(),
                baseY = rng.nextFloat(),
                speedX = 0.16f + rng.nextFloat() * 0.28f,
                speedY = 0.14f + rng.nextFloat() * 0.26f,
                phase = rng.nextFloat() * (2f * PI.toFloat()),
                ampX = 0.025f + rng.nextFloat() * 0.045f,
                ampY = 0.025f + rng.nextFloat() * 0.045f,
                radiusDp = 1.0f + rng.nextFloat() * 1.4f,
                baseAlpha = 0.18f + rng.nextFloat() * 0.24f,
            )
        }
    }

    var timeSec by remember { mutableStateOf(0f) }
    var rippleOrigin by remember { mutableStateOf<Offset?>(null) }
    var rippleStartSec by remember { mutableStateOf(-10f) }
    var frameTick by remember { mutableLongStateOf(0L) }

    val context = LocalContext.current
    val reducedMotion = remember(context) {
        runCatching {
            Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
        }.getOrDefault(false)
    }

    LaunchedEffect(reducedMotion) {
        if (reducedMotion) return@LaunchedEffect
        val startNanos = withFrameNanos { it }
        while (true) {
            withFrameNanos { now ->
                timeSec = (now - startNanos) / 1_000_000_000f
                frameTick = now
            }
        }
    }

    val positions = remember { Array(particles.size) { Offset.Zero } }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black)
            .pointerInput(Unit) {
                detectTapGestures { offset ->
                    rippleOrigin = offset
                    rippleStartSec = timeSec
                }
            },
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            if (frameTick == -1L) return@Canvas
            val w = size.width
            val h = size.height
            val t = timeSec

            val rip = rippleOrigin
            val ripAge = t - rippleStartSec
            val rippleActive = rip != null && ripAge in 0f..1.2f

            for (i in particles.indices) {
                val p = particles[i]
                var px = (p.baseX + p.ampX * sin(t * p.speedX + p.phase)) * w
                var py = (p.baseY + p.ampY * cos(t * p.speedY + p.phase * 1.13f)) * h
                if (rippleActive) {
                    val dx = px - rip.x
                    val dy = py - rip.y
                    val dist = hypot(dx, dy).coerceAtLeast(1f)
                    if (dist < 220f) {
                        val force = (1f - dist / 220f) * (1f - ripAge / 1.2f) * 28f
                        px += (dx / dist) * force
                        py += (dy / dist) * force
                    }
                }
                positions[i] = Offset(px, py)
            }

            // Ultra-faint hairline connections between nearby nodes
            val maxLinkDist = 140f
            for (i in positions.indices) {
                val a = positions[i]
                for (j in i + 1 until positions.size) {
                    val b = positions[j]
                    val d = hypot(a.x - b.x, a.y - b.y)
                    if (d < maxLinkDist) {
                        val alpha = ((1f - d / maxLinkDist) * 0.085f * intensity).coerceIn(0f, 0.12f)
                        drawLine(
                            color = Color.White.copy(alpha = alpha),
                            start = a,
                            end = b,
                            strokeWidth = 0.8f,
                        )
                    }
                }
            }

            // Crisp, minimal white dust particles
            for (i in particles.indices) {
                val p = particles[i]
                val pos = positions[i]
                val twinkle = 0.65f + 0.35f * sin(t * 1.4f + p.phase)
                val alpha = (p.baseAlpha * twinkle * intensity).coerceIn(0f, 0.55f)
                drawCircle(
                    color = Color.White.copy(alpha = alpha),
                    radius = p.radiusDp.dp.toPx(),
                    center = pos,
                )
            }

            // Subtle white tap ripple
            if (rippleActive) {
                val progress = (ripAge / 1.2f).coerceIn(0f, 1f)
                drawCircle(
                    color = Color.White.copy(alpha = (1f - progress) * 0.22f),
                    radius = 18f + progress * 170f,
                    center = rip,
                    style = Stroke(width = 1.4f * (1f - progress) + 0.5f),
                )
            }
        }
        content()
    }
}

/**
 * Minimal monochrome geometric NexTera emblem with slow orbital rotation.
 */
@Composable
fun NexTeraLogo(
    size: Dp = 44.dp,
    animated: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val reducedMotion = remember(context) {
        runCatching {
            Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
        }.getOrDefault(false)
    }
    val effectiveAnimated = animated && !reducedMotion
    val infinite = rememberInfiniteTransition(label = "nexteraLogo")
    val spin by if (effectiveAnimated) {
        infinite.animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(tween(18000, easing = LinearEasing), RepeatMode.Restart),
            label = "logoSpin",
        )
    } else {
        remember { mutableStateOf(0f) }
    }
    val pulse by if (effectiveAnimated) {
        infinite.animateFloat(
            initialValue = 0.96f,
            targetValue = 1.03f,
            animationSpec = infiniteRepeatable(tween(2400, easing = FastOutSlowInEasing), RepeatMode.Reverse),
            label = "logoPulse",
        )
    } else {
        remember { mutableStateOf(1f) }
    }

    Canvas(modifier = modifier.size(size)) {
        val cx = this.size.width / 2f
        val cy = this.size.height / 2f
        val r = this.size.minDimension / 2f

        // Thin monochrome orbital ring + single white dot
        rotate(spin, pivot = Offset(cx, cy)) {
            drawCircle(
                color = Color.White.copy(alpha = 0.36f),
                radius = r * 0.80f,
                center = Offset(cx, cy),
                style = Stroke(width = r * 0.055f, cap = StrokeCap.Round),
            )
            drawCircle(
                color = Color.White,
                radius = r * 0.085f,
                center = Offset(cx + r * 0.80f, cy),
            )
        }

        // Core crisp white 4-point star
        val outer = r * 0.50f * pulse
        val inner = outer * 0.26f
        val star = Path().apply {
            moveTo(cx, cy - outer)
            lineTo(cx + inner, cy - inner)
            lineTo(cx + outer, cy)
            lineTo(cx + inner, cy + inner)
            lineTo(cx, cy + outer)
            lineTo(cx - inner, cy + inner)
            lineTo(cx - outer, cy)
            lineTo(cx - inner, cy - inner)
            close()
        }
        drawPath(
            path = star,
            color = Color.White,
        )
    }
}

/**
 * Clean minimal dark card with crisp white hairline border and subtle spring press.
 */
@Composable
fun GlassCard(
    modifier: Modifier = Modifier,
    borderColor: Color = NexTeraColors.BorderSubtle,
    backgroundColor: Color = NexTeraColors.SurfaceCard,
    cornerRadius: Dp = 14.dp,
    onClick: (() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed && onClick != null) 0.975f else 1f,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow, dampingRatio = Spring.DampingRatioNoBouncy),
        label = "cardScale",
    )
    Surface(
        modifier = modifier
            .scale(scale)
            .then(
                if (onClick != null) {
                    Modifier.clickable(
                        interactionSource = interactionSource,
                        indication = null,
                        onClick = onClick,
                    )
                } else {
                    Modifier
                },
            ),
        shape = RoundedCornerShape(cornerRadius),
        color = backgroundColor,
        border = BorderStroke(1.dp, borderColor),
        content = content,
    )
}
