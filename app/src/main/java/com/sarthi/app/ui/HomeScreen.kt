package com.sarthi.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.sarthi.app.R
import com.sarthi.app.agent.PersistedTask
import com.sarthi.app.agent.StepLogKind
import com.sarthi.app.agent.TaskStatus
import com.sarthi.app.agent.TaskUiState
import com.sarthi.app.gemini.LiveConnectionState
import com.sarthi.app.voice.VoiceUiState

/**
 * Minimal, focused Home tab:
 * Orb, voice start/stop button, compact quick actions, and recent activity.
 * Quotas, detailed setup, models, and tools live in their dedicated tabs.
 */
@Composable
fun HomeScreen(
    hasSavedKey: Boolean,
    isAccessibilityEnabled: Boolean,
    voiceState: VoiceUiState,
    taskState: TaskUiState,
    latestResultCard: ResultCard?,
    pausedTask: PersistedTask?,
    contentPadding: PaddingValues = PaddingValues(),
    onStartVoice: () -> Unit,
    onStopVoice: () -> Unit,
    onOpenQuickCommand: () -> Unit,
    onOpenChat: () -> Unit,
    onOpenFiles: () -> Unit,
    onOpenHistory: () -> Unit,
    onOpenSettings: () -> Unit,
    onResumeTask: () -> Unit,
    onDiscardPausedTask: () -> Unit,
    onStopTask: () -> Unit,
    onClearLog: () -> Unit,
    onCopyResult: (String) -> Unit,
    onShareResult: (String) -> Unit,
    onOpenResultLink: (String) -> Unit,
    onRetryResult: (String) -> Unit,
    onDismissResult: () -> Unit,
) {
    val isActive = taskState.status == TaskStatus.RUNNING || taskState.status == TaskStatus.ASKING_USER
    val missingCoreSetup = !hasSavedKey || !isAccessibilityEnabled
    val reducedMotion = rememberReducedMotion()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(contentPadding)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        // 1. Minimal Header
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                NexTeraLogo(size = 36.dp, animated = !reducedMotion)
                Column {
                    Text(
                        text = "NexTera",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                    )
                    val statusLabel = when {
                        voiceState.connectionState == LiveConnectionState.CONNECTED -> "Voice connected"
                        isActive -> "Running step ${taskState.currentStep}"
                        hasSavedKey && isAccessibilityEnabled -> "Ready"
                        else -> "Setup needed"
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        StatusDot(active = !missingCoreSetup, size = 6.dp)
                        Text(
                            text = statusLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = NexTeraColors.TextSecondary,
                        )
                    }
                }
            }
            if (isActive) {
                Button(
                    onClick = onStopTask,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = NexTeraColors.IndicatorRed,
                        contentColor = Color.White,
                    ),
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text("STOP")
                }
            }
        }

        // 2. Compact missing-setup warning (links straight to Settings)
        AnimatedVisibility(
            visible = missingCoreSetup,
            enter = fadeIn() + expandVertically(),
            exit = fadeOut() + shrinkVertically(),
        ) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onOpenSettings),
                shape = RoundedCornerShape(14.dp),
                color = Color(0xFF1A1010),
                border = BorderStroke(1.dp, NexTeraColors.IndicatorRed.copy(alpha = 0.65f)),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    StatusDot(active = false)
                    Text(
                        text = when {
                            !hasSavedKey -> "Add your API key in Settings to start."
                            else -> "Enable Accessibility in Settings for phone actions."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.White,
                        modifier = Modifier.weight(1f),
                    )
                    NexTeraLineIcon(
                        iconRes = R.drawable.ic_line_chevron_right,
                        tint = NexTeraColors.TextSecondary,
                        size = 18.dp,
                    )
                }
            }
        }

        // 3. Hero Orb + Explicit Voice Start/Stop Button
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            HeroVoiceOrb(
                isRunning = voiceState.isRunning,
                enabled = hasSavedKey,
                reducedMotion = reducedMotion,
                onClick = if (voiceState.isRunning) onStopVoice else onStartVoice,
            )
            Button(
                onClick = if (voiceState.isRunning) onStopVoice else onStartVoice,
                enabled = hasSavedKey,
                colors = if (voiceState.isRunning) {
                    ButtonDefaults.buttonColors(
                        containerColor = NexTeraColors.IndicatorRed,
                        contentColor = Color.White,
                    )
                } else {
                    ButtonDefaults.buttonColors(
                        containerColor = Color.White,
                        contentColor = Color.Black,
                    )
                },
                shape = RoundedCornerShape(24.dp),
                modifier = Modifier.heightIn(min = 50.dp),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    NexTeraLineIcon(
                        iconRes = if (voiceState.isRunning) R.drawable.ic_line_stop else R.drawable.ic_line_mic,
                        tint = if (voiceState.isRunning) Color.White else Color.Black,
                        size = 18.dp,
                    )
                    Text(
                        text = if (voiceState.isRunning) "Stop Voice" else "Start Voice",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }

        // 4. Quick Actions (Ask, Run task, Files)
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SectionHeaderText("Quick actions")
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                QuickActionTile(
                    iconRes = R.drawable.ic_line_chat,
                    label = "Ask",
                    onClick = onOpenChat,
                    modifier = Modifier.weight(1f),
                )
                QuickActionTile(
                    iconRes = R.drawable.ic_line_play,
                    label = if (taskState.status == TaskStatus.ASKING_USER) "Reply" else "Run task",
                    onClick = onOpenQuickCommand,
                    modifier = Modifier.weight(1f),
                )
                QuickActionTile(
                    iconRes = R.drawable.ic_line_files,
                    label = "Files",
                    onClick = onOpenFiles,
                    modifier = Modifier.weight(1f),
                )
            }
        }

        // 5. Paused Task Banner (only when a task is paused)
        AnimatedVisibility(
            visible = pausedTask != null && !isActive,
            enter = fadeIn() + expandVertically(),
            exit = fadeOut() + shrinkVertically(),
        ) {
            pausedTask?.let { paused ->
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    color = NexTeraColors.SurfaceCard,
                    border = BorderStroke(1.dp, NexTeraColors.BorderStrong),
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            StatusDot(active = true)
                            Text(
                                "Paused task",
                                style = MaterialTheme.typography.titleSmall,
                                color = Color.White,
                            )
                        }
                        Text(
                            paused.goal,
                            style = MaterialTheme.typography.bodyMedium,
                            color = Color.White,
                        )
                        paused.pauseReason?.let {
                            Text(it, style = MaterialTheme.typography.bodySmall, color = NexTeraColors.TextSecondary)
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Button(
                                onClick = onResumeTask,
                                enabled = hasSavedKey && isAccessibilityEnabled,
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp),
                            ) { Text("Resume") }
                            OutlinedButton(
                                onClick = onDiscardPausedTask,
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp),
                            ) { Text("Discard") }
                        }
                    }
                }
            }
        }

        // 6. Recent Activity (latest result card + compact log tail)
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SectionHeaderText("Recent activity")
                TextButton(
                    onClick = onOpenHistory,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text("View all", color = NexTeraColors.TextSecondary)
                }
            }

            latestResultCard?.let { card ->
                ResultCardView(
                    card = card,
                    onCopy = onCopyResult,
                    onShare = onShareResult,
                    onOpenLink = onOpenResultLink,
                    onRetry = onRetryResult,
                    onDismiss = onDismissResult,
                )
            }

            if (taskState.logs.isNotEmpty()) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    color = NexTeraColors.SurfaceCard,
                    border = BorderStroke(1.dp, NexTeraColors.BorderSubtle),
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                "Latest steps",
                                style = MaterialTheme.typography.labelLarge,
                                color = Color.White,
                            )
                            if (!isActive) {
                                TextButton(
                                    onClick = onClearLog,
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) {
                                    Text("Clear", color = NexTeraColors.TextSecondary)
                                }
                            }
                        }
                        for (entry in taskState.logs.takeLast(5)) {
                            val prefix = if (entry.step > 0) "[${entry.step}] " else ""
                            val color = when (entry.kind) {
                                StepLogKind.ERROR, StepLogKind.SAFETY -> NexTeraColors.IndicatorRed
                                StepLogKind.DONE -> NexTeraColors.IndicatorGreen
                                else -> NexTeraColors.TextSecondary
                            }
                            Text(
                                text = "$prefix${entry.message}",
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                                color = color,
                            )
                        }
                    }
                }
            } else if (latestResultCard == null) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    color = NexTeraColors.SurfaceCard,
                    border = BorderStroke(1.dp, NexTeraColors.BorderSubtle),
                ) {
                    Text(
                        text = "No recent activity yet. Start Voice or tap Run task to begin.",
                        style = MaterialTheme.typography.bodySmall,
                        color = NexTeraColors.TextSecondary,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(20.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun HeroVoiceOrb(
    isRunning: Boolean,
    enabled: Boolean,
    reducedMotion: Boolean,
    onClick: () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val pressScale by animateFloatAsState(
        targetValue = if (pressed && enabled) 0.95f else 1f,
        animationSpec = if (reducedMotion) tween(0) else spring(
            stiffness = Spring.StiffnessMediumLow,
            dampingRatio = Spring.DampingRatioNoBouncy,
        ),
        label = "orbPress",
    )

    val ring1: Float
    val ring2: Float
    if (reducedMotion) {
        ring1 = 0.88f
        ring2 = 0.74f
    } else {
        val infinite = rememberInfiniteTransition(label = "heroOrb")
        val r1 by infinite.animateFloat(
            initialValue = 0.78f,
            targetValue = 1.0f,
            animationSpec = infiniteRepeatable(tween(2600, easing = FastOutSlowInEasing), RepeatMode.Reverse),
            label = "ring1",
        )
        val r2 by infinite.animateFloat(
            initialValue = 0.92f,
            targetValue = 0.76f,
            animationSpec = infiniteRepeatable(tween(2100, easing = FastOutSlowInEasing), RepeatMode.Reverse),
            label = "ring2",
        )
        ring1 = r1
        ring2 = r2
    }

    Box(
        modifier = Modifier
            .size(168.dp)
            .scale(pressScale)
            .clickable(
                enabled = enabled,
                interactionSource = interactionSource,
                indication = null,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val c = Offset(size.width / 2f, size.height / 2f)
            val baseR = size.minDimension / 2f
            val ringColor = if (isRunning) NexTeraColors.IndicatorRed else Color.White
            drawCircle(
                color = ringColor.copy(alpha = if (enabled) 0.16f else 0.08f),
                radius = baseR * ring1,
                center = c,
                style = Stroke(width = 1.2.dp.toPx()),
            )
            drawCircle(
                color = ringColor.copy(alpha = if (enabled) 0.28f else 0.12f),
                radius = baseR * ring2,
                center = c,
                style = Stroke(width = 1.2.dp.toPx()),
            )
        }
        Surface(
            modifier = Modifier.size(104.dp),
            shape = CircleShape,
            color = Color(0xCC0C0C0F),
            border = BorderStroke(
                width = 1.5.dp,
                color = when {
                    isRunning -> NexTeraColors.IndicatorRed
                    enabled -> Color.White.copy(alpha = 0.85f)
                    else -> Color.White.copy(alpha = 0.25f)
                },
            ),
        ) {
            Box(contentAlignment = Alignment.Center) {
                NexTeraLogo(size = 48.dp, animated = !reducedMotion && isRunning)
            }
        }
    }
}
