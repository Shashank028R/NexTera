package com.sarthi.app.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sarthi.app.agent.PersistedTask
import com.sarthi.app.agent.TaskUiState
import com.sarthi.app.voice.ScreenShareStats
import com.sarthi.app.voice.VoiceUiState

/**
 * Full-screen dark NexTera Live interface (original design, no Google logos).
 * Soft bottom gradient glow reacts smoothly to mic/output RMS levels and visual state.
 */
@Composable
fun LiveVoiceScreen(
    voiceState: VoiceUiState,
    shareStats: ScreenShareStats = ScreenShareStats(),
    taskState: TaskUiState,
    pausedTask: PersistedTask?,
    taskInput: String,
    onTaskInputChanged: (String) -> Unit,
    onRunTask: () -> Unit,
    onToggleScreenShare: () -> Unit,
    onToggleWatchAndGuide: () -> Unit = {},
    onResumeTask: () -> Unit,
    onDiscardPausedTask: () -> Unit,
    onToggleMute: () -> Unit,
    onEndVoice: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenHistory: () -> Unit,
    initialShowKeyboard: Boolean = false,
) {
    val visualState = resolveVisualState(voiceState, taskState)
    var showKeyboardInput by remember(initialShowKeyboard) { mutableStateOf(initialShowKeyboard) }
    val captionScroll = rememberScrollState()

    val (glowPrimaryTarget, glowSecondaryTarget) = when (visualState) {
        NexTeraVisualState.IDLE -> Color(0xFF1F3B6D) to Color(0xFF0D1B2A)
        NexTeraVisualState.CONNECTING -> Color(0xFF3F51B5) to Color(0xFF00ACC1)
        NexTeraVisualState.LISTENING -> Color(0xFF00B4D8) to Color(0xFF0077B6)
        NexTeraVisualState.THINKING -> Color(0xFF7C4DFF) to Color(0xFF2979FF)
        NexTeraVisualState.ACTING -> Color(0xFFFFB300) to Color(0xFF00ACC1)
        NexTeraVisualState.SPEAKING -> Color(0xFF00E5A0) to Color(0xFF26C6DA)
        NexTeraVisualState.ERROR -> Color(0xFFE53935) to Color(0xFF5D1418)
    }

    val glowPrimary by animateColorAsState(glowPrimaryTarget, animationSpec = tween(420), label = "glowPrimary")
    val glowSecondary by animateColorAsState(glowSecondaryTarget, animationSpec = tween(420), label = "glowSecondary")
    val smoothLevel by animateFloatAsState(
        targetValue = voiceState.audioLevel.coerceIn(0f, 1f),
        animationSpec = tween(110),
        label = "audioLevel",
    )

    // Subtle breathing pulse only while session is not idle.
    val breathe = if (visualState != NexTeraVisualState.IDLE) {
        val infinite = rememberInfiniteTransition(label = "glowPulse")
        val value by infinite.animateFloat(
            initialValue = 0.78f,
            targetValue = 1.0f,
            animationSpec = infiniteRepeatable(
                animation = tween(1500, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "pulseVal",
        )
        value
    } else {
        0.55f
    }

    LaunchedEffect(voiceState.transcriptLog.size, voiceState.lastModelTranscript, voiceState.lastUserTranscript) {
        captionScroll.animateScrollTo(captionScroll.maxValue)
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF06080F))
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        // Bottom soft gradient glow reacting to audio level and agent state
        Canvas(modifier = Modifier.fillMaxSize()) {
            val intensity = (0.35f + smoothLevel * 0.65f) * breathe
            val center = Offset(size.width / 2f, size.height * 0.98f)
            val radius = size.width * (0.85f + smoothLevel * 0.45f) * breathe
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        glowPrimary.copy(alpha = (0.58f * intensity).coerceIn(0f, 0.72f)),
                        glowSecondary.copy(alpha = (0.32f * intensity).coerceIn(0f, 0.42f)),
                        Color.Transparent,
                    ),
                    center = center,
                    radius = radius,
                ),
                center = center,
                radius = radius,
            )
            // Soft horizontal wash along the very bottom edge
            drawRect(
                brush = Brush.verticalGradient(
                    colors = listOf(
                        Color.Transparent,
                        glowSecondary.copy(alpha = (0.28f * intensity).coerceIn(0f, 0.36f)),
                    ),
                    startY = size.height * 0.62f,
                    endY = size.height,
                ),
            )
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            // Top bar
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "NexTera",
                    color = Color.White,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                )
                Row {
                    TextButton(onClick = onOpenHistory) {
                        Text("History", color = Color(0xFFB8C7E0))
                    }
                    TextButton(onClick = onOpenSettings) {
                        Text("Settings", color = Color(0xFFB8C7E0))
                    }
                }
            }

            // Center state + live captions
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(captionScroll)
                    .padding(vertical = 16.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                // Status chip
                Surface(
                    color = glowPrimary.copy(alpha = 0.2f),
                    shape = RoundedCornerShape(50),
                ) {
                    Text(
                        text = buildString {
                            append(visualState.label)
                            if (voiceState.isScreenSharing) {
                                append(if (shareStats.isPausedProtected) " • Paused (protected)" else " • Screen live")
                            }
                            if (voiceState.watchAndGuide) append(" • Guide only")
                            if (voiceState.isMuted) append(" • Muted")
                            if (voiceState.hasResumptionHandle) append(" • Saved")
                        },
                        color = Color.White,
                        style = MaterialTheme.typography.labelLarge,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                }

                if (shareStats.isActive || shareStats.framesSent > 0 || shareStats.framesSkippedBlocked > 0) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "Frames — sent: ${shareStats.framesSent} • unchanged: ${shareStats.framesSkippedUnchanged} • blocked: ${shareStats.framesSkippedBlocked}",
                        color = if (shareStats.isPausedProtected) Color(0xFFFFAB91) else Color(0xFF80E5FF),
                        style = MaterialTheme.typography.labelSmall,
                    )
                }

                Spacer(modifier = Modifier.height(20.dp))

                // Active captions
                val liveLine = when {
                    voiceState.errorMessage != null -> voiceState.errorMessage
                    voiceState.lastModelTranscript.isNotBlank() -> voiceState.lastModelTranscript
                    voiceState.lastUserTranscript.isNotBlank() -> "\"${voiceState.lastUserTranscript}\""
                    taskState.logs.isNotEmpty() -> taskState.logs.last().message
                    else -> "Speak in Hindi or English"
                }
                Text(
                    text = liveLine,
                    color = if (visualState == NexTeraVisualState.ERROR) Color(0xFFFF8A80) else Color.White,
                    fontSize = 22.sp,
                    lineHeight = 30.sp,
                    fontWeight = FontWeight.Medium,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(horizontal = 8.dp),
                )

                if (voiceState.transcriptLog.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(20.dp))
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        voiceState.transcriptLog.takeLast(4).forEach { entry ->
                            Text(
                                text = "${entry.speaker}: ${entry.text}",
                                color = if (entry.speaker == "You") Color(0xFF9FB4D6) else Color(0xFFE6EDF8),
                                style = MaterialTheme.typography.bodyMedium,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }

                if (pausedTask != null && visualState != NexTeraVisualState.ACTING) {
                    Spacer(modifier = Modifier.height(16.dp))
                    Surface(
                        color = Color(0xFF1F273B),
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = "Paused: ${pausedTask.goal}",
                                color = Color.White,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                            pausedTask.pauseReason?.let {
                                Text(it, color = Color(0xFFB8C7E0), style = MaterialTheme.typography.bodySmall)
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(onClick = onResumeTask, modifier = Modifier.weight(1f)) {
                                    Text("Resume")
                                }
                                TextButton(onClick = onDiscardPausedTask, modifier = Modifier.weight(1f)) {
                                    Text("Discard", color = Color(0xFFFFAB91))
                                }
                            }
                        }
                    }
                }
            }

            // Optional inline keyboard command box
            if (showKeyboardInput) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = taskInput,
                        onValueChange = onTaskInputChanged,
                        placeholder = { Text("Type a command…", color = Color(0xFF8EA1BE)) },
                        singleLine = true,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = Color.White,
                            unfocusedTextColor = Color.White,
                            focusedBorderColor = glowPrimary,
                            unfocusedBorderColor = Color(0xFF394967),
                        ),
                        modifier = Modifier.weight(1f),
                    )
                    Button(
                        onClick = {
                            onRunTask()
                            showKeyboardInput = false
                        },
                        enabled = taskInput.isNotBlank(),
                    ) {
                        Text("Go")
                    }
                }
            }

            // Four round bottom buttons: Mic Mute, Keyboard, Screen Share, End
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 12.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RoundControlButton(
                    symbol = if (voiceState.isMuted) "🔇" else "🎙",
                    label = if (voiceState.isMuted) "Unmute" else "Mute",
                    containerColor = if (voiceState.isMuted) Color(0xFF5D2A2A) else Color(0xFF1E2638),
                    onClick = onToggleMute,
                )
                RoundControlButton(
                    symbol = "⌨",
                    label = "Type",
                    containerColor = if (showKeyboardInput) glowPrimary.copy(alpha = 0.45f) else Color(0xFF1E2638),
                    onClick = { showKeyboardInput = !showKeyboardInput },
                )
                RoundControlButton(
                    symbol = "📺",
                    label = if (voiceState.isScreenSharing) "Stop Share" else "Screen",
                    containerColor = if (voiceState.isScreenSharing) Color(0xFF007A99) else Color(0xFF1E2638),
                    onClick = onToggleScreenShare,
                )
                RoundControlButton(
                    symbol = "👁",
                    label = if (voiceState.watchAndGuide) "Guiding" else "Guide",
                    containerColor = if (voiceState.watchAndGuide) Color(0xFF6A1B9A) else Color(0xFF1E2638),
                    onClick = onToggleWatchAndGuide,
                )
                RoundControlButton(
                    symbol = "✕",
                    label = "End",
                    containerColor = Color(0xFFD32F2F),
                    onClick = onEndVoice,
                )
            }
        }
    }
}

@Composable
private fun RoundControlButton(
    symbol: String,
    label: String,
    containerColor: Color,
    onClick: () -> Unit,
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            modifier = Modifier
                .size(60.dp)
                .clip(CircleShape)
                .background(containerColor)
                .clickable(onClick = onClick)
                .semantics { contentDescription = label },
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = symbol,
                color = Color.White,
                fontSize = 22.sp,
                textAlign = TextAlign.Center,
            )
        }
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = label,
            color = Color(0xFFB8C7E0),
            style = MaterialTheme.typography.labelSmall,
        )
    }
}
