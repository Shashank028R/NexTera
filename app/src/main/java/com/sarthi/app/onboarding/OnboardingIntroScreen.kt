package com.sarthi.app.onboarding

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.sarthi.app.about.AppInfoConstants
import com.sarthi.app.ui.NexTeraColors
import com.sarthi.app.ui.NexTeraLogo
import com.sarthi.app.ui.rememberReducedMotion
import kotlinx.coroutines.delay

/**
 * Short, skippable black-and-white orb intro shown once on first launch.
 * Automatically respects Android's reduced-motion setting.
 */
@Composable
fun OnboardingIntroScreen(
    onFinished: () -> Unit,
) {
    val reducedMotion = rememberReducedMotion()
    LaunchedEffect(reducedMotion) {
        if (!reducedMotion) {
            delay(3_200L)
            onFinished()
        }
    }

    val ringScale: Float
    if (reducedMotion) {
        ringScale = 0.86f
    } else {
        val infinite = rememberInfiniteTransition(label = "introOrb")
        val anim by infinite.animateFloat(
            initialValue = 0.72f,
            targetValue = 1.0f,
            animationSpec = infiniteRepeatable(
                animation = tween(1500, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "introRing",
        )
        ringScale = anim
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 24.dp, vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        Box(modifier = Modifier.fillMaxWidth()) {
            TextButton(
                onClick = onFinished,
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .heightIn(min = 48.dp),
            ) {
                Text("Skip", color = NexTeraColors.TextSecondary)
            }
        }

        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            Box(
                modifier = Modifier.size(190.dp),
                contentAlignment = Alignment.Center,
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val center = Offset(size.width / 2f, size.height / 2f)
                    val baseR = size.minDimension / 2f
                    drawCircle(
                        color = Color.White.copy(alpha = 0.20f),
                        radius = baseR * ringScale,
                        center = center,
                        style = Stroke(width = 1.2.dp.toPx()),
                    )
                    drawCircle(
                        color = Color.White.copy(alpha = 0.34f),
                        radius = baseR * (0.64f + (1f - ringScale) * 0.25f),
                        center = center,
                        style = Stroke(width = 1.2.dp.toPx()),
                    )
                }
                Surface(
                    modifier = Modifier.size(104.dp),
                    shape = CircleShape,
                    color = Color(0xFF0A0A0D),
                    border = BorderStroke(1.5.dp, Color.White.copy(alpha = 0.85f)),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        NexTeraLogo(size = 50.dp, animated = !reducedMotion)
                    }
                }
            }
            Text(
                text = AppInfoConstants.APP_NAME,
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
                color = Color.White,
            )
            Text(
                text = "Personal voice & action assistant.\nNo wake word. Your own keys. Safety first.",
                style = MaterialTheme.typography.bodyMedium,
                color = NexTeraColors.TextSecondary,
                textAlign = TextAlign.Center,
            )
        }

        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Button(
                onClick = onFinished,
                colors = ButtonDefaults.buttonColors(
                    containerColor = Color.White,
                    contentColor = Color.Black,
                ),
                shape = RoundedCornerShape(24.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 50.dp),
            ) {
                Text("Continue", fontWeight = FontWeight.SemiBold)
            }
            Text(
                text = "${AppInfoConstants.MIN_ANDROID_LABEL} • v${AppInfoConstants.versionLabel}",
                style = MaterialTheme.typography.labelSmall,
                color = NexTeraColors.TextMuted,
            )
            Spacer(modifier = Modifier.height(4.dp))
        }
    }
}
