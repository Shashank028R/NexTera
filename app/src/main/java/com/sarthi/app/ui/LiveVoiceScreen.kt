package com.sarthi.app.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sarthi.app.R
import com.sarthi.app.agent.PersistedTask
import com.sarthi.app.agent.TaskUiState
import com.sarthi.app.voice.ScreenShareStats
import com.sarthi.app.voice.VoiceUiState

/**
 * Full-screen Live Voice UI (intentionally no bottom navigation bar).
 * Always keeps a clear Close/Back control, STOP button, and surfaces any active
 * SafetyGate approval notice clearly on screen.
 */
@Composable
fun LiveVoiceScreen(
    voiceState: VoiceUiState,
    shareStats: ScreenShareStats = ScreenShareStats(),
    taskState: TaskUiState,
    pausedTask: PersistedTask?,
    pendingConfirmNotice: String? = null,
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
    val reducedMotion = rememberReducedMotion()
    var showKeyboardInput by remember(initialShowKeyboard) { mutableStateOf(initialShowKeyboard) }
    val captionScroll = rememberScrollState()

    val indicatorTarget = when (visualState) {
        NexTeraVisualState.ERROR -> NexTeraColors.IndicatorRed
        NexTeraVisualState.LISTENING,
        NexTeraVisualState.SPEAKING,
        NexTeraVisualState.ACTING -> NexTeraColors.IndicatorGreen
        else -> Color.White
    }
    val indicatorColor by animateColorAsState(
        targetValue = indicatorTarget,
        animationSpec = tween(if (reducedMotion) 0 else 280),
        label = "liveIndicator",
    )
    val smoothLevel by animateFloatAsState(
        targetValue = if (reducedMotion) 0f else voiceState.audioLevel.coerceIn(0f, 1f),
        animationSpec = tween(if (reducedMotion) 0 else 110),
        label = "audioLevel",
    )

    val breathe = if (!reducedMotion && visualState != NexTeraVisualState.IDLE) {
        val infinite = rememberInfiniteTransition(label = "livePulse")
        val value by infinite.animateFloat(
            initialValue = 0.88f,
            targetValue = 1.0f,
            animationSpec = infiniteRepeatable(
                animation = tween(1600, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "pulseVal",
        )
        value
    } else {
        0.75f
    }

    LaunchedEffect(voiceState.transcriptLog.size, voiceState.lastModelTranscript, voiceState.lastUserTranscript) {
        captionScroll.animateScrollTo(captionScroll.maxValue)
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            // Top bar: clear Back/Close control + STOP always reachable and never clipped
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Surface(
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(24.dp))
                        .clickable(onClick = onEndVoice)
                        .semantics { contentDescription = "Close live voice" },
                    shape = RoundedCornerShape(24.dp),
                    color = Color(0xCC0A0A0A),
                    border = BorderStroke(1.dp, NexTeraColors.BorderSubtle),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        NexTeraLineIcon(
                            iconRes = R.drawable.ic_line_back,
                            tint = Color.White,
                            size = 18.dp,
                        )
                        Text(
                            "Close",
                            color = Color.White,
                            style = MaterialTheme.typography.labelLarge,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }

                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.End),
                ) {
                    TextButton(
                        onClick = onOpenHistory,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                        modifier = Modifier
                            .weight(1f, fill = false)
                            .heightIn(min = 48.dp),
                    ) {
                        Text(
                            "History",
                            color = NexTeraColors.TextSecondary,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    TextButton(
                        onClick = onOpenSettings,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                        modifier = Modifier
                            .weight(1f, fill = false)
                            .heightIn(min = 48.dp),
                    ) {
                        Text(
                            "Settings",
                            color = NexTeraColors.TextSecondary,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Button(
                        onClick = onEndVoice,
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = NexTeraColors.IndicatorRed,
                            contentColor = Color.White,
                        ),
                        shape = RoundedCornerShape(24.dp),
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(
                            "STOP",
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
            }

            // Center state + pending approval notice + live captions
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(captionScroll)
                    .padding(vertical = 16.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                NexTeraLogo(
                    size = (60f + smoothLevel * 18f * breathe).dp,
                    animated = !reducedMotion && visualState != NexTeraVisualState.IDLE,
                )
                Spacer(modifier = Modifier.height(16.dp))
                Surface(
                    color = Color(0xCC0A0A0A),
                    shape = RoundedCornerShape(50),
                    border = BorderStroke(1.dp, NexTeraColors.BorderSubtle),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(
                                    if (voiceState.isMuted || shareStats.isPausedProtected || visualState == NexTeraVisualState.ERROR) {
                                        NexTeraColors.IndicatorRed
                                    } else {
                                        indicatorColor
                                    },
                                ),
                        )
                        Text(
                            text = buildString {
                                append(visualState.label)
                                if (voiceState.isScreenSharing) {
                                    append(if (shareStats.isPausedProtected) " • Paused" else " • Sharing")
                                }
                                if (voiceState.watchAndGuide) append(" • Guide")
                                if (voiceState.isMuted) append(" • Muted")
                                if (voiceState.hasResumptionHandle) append(" • Saved")
                            },
                            color = Color.White,
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                }

                // Surface any active SafetyGate approval prompt right on Live Voice screen
                pendingConfirmNotice?.takeIf { it.isNotBlank() }?.let { raw ->
                    Spacer(modifier = Modifier.height(14.dp))
                    val isVoiceEligible = raw.startsWith("VOICE_ELIGIBLE|")
                    val textBody = raw.removePrefix("VOICE_ELIGIBLE|").removePrefix("TAP_ONLY|")
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(16.dp),
                        color = Color(0xE60C0C0F),
                        border = BorderStroke(
                            1.5.dp,
                            if (isVoiceEligible) NexTeraColors.IndicatorGreen else NexTeraColors.IndicatorRed,
                        ),
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = "Approval required",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = Color.White,
                            )
                            Text(
                                text = textBody,
                                style = MaterialTheme.typography.bodyMedium,
                                color = Color.White,
                            )
                            Text(
                                text = if (isVoiceEligible) {
                                    "Say \"Allow\" or use the confirmation card on screen."
                                } else {
                                    "Tap Allow or Deny on the confirmation card on screen."
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = if (isVoiceEligible) NexTeraColors.IndicatorGreen else NexTeraColors.IndicatorRed,
                            )
                        }
                    }
                }

                if (shareStats.isActive || shareStats.framesSent > 0 || shareStats.framesSkippedBlocked > 0) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "Frames — sent: ${shareStats.framesSent} • unchanged: ${shareStats.framesSkippedUnchanged} • blocked: ${shareStats.framesSkippedBlocked}",
                        color = if (shareStats.isPausedProtected) NexTeraColors.IndicatorRed else NexTeraColors.TextSecondary,
                        style = MaterialTheme.typography.labelSmall,
                    )
                }

                Spacer(modifier = Modifier.height(22.dp))

                val liveLine = when {
                    voiceState.errorMessage != null -> voiceState.errorMessage
                    voiceState.lastModelTranscript.isNotBlank() -> voiceState.lastModelTranscript
                    voiceState.lastUserTranscript.isNotBlank() -> "\"${voiceState.lastUserTranscript}\""
                    taskState.logs.isNotEmpty() -> taskState.logs.last().message
                    else -> "Speak in Hindi or English"
                }
                Text(
                    text = liveLine,
                    color = if (visualState == NexTeraVisualState.ERROR) NexTeraColors.IndicatorRed else Color.White,
                    fontSize = 21.sp,
                    lineHeight = 29.sp,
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
                                color = if (entry.speaker == "You") NexTeraColors.TextSecondary else Color.White,
                                style = MaterialTheme.typography.bodyMedium,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }

                if (pausedTask != null && visualState != NexTeraVisualState.ACTING) {
                    Spacer(modifier = Modifier.height(16.dp))
                    GlassCard(
                        modifier = Modifier.fillMaxWidth(),
                        borderColor = NexTeraColors.BorderSubtle,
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
                                Text(it, color = NexTeraColors.TextSecondary, style = MaterialTheme.typography.bodySmall)
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(
                                    onClick = onResumeTask,
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp),
                                ) { Text("Resume") }
                                TextButton(
                                    onClick = onDiscardPausedTask,
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp),
                                ) { Text("Discard", color = NexTeraColors.IndicatorRed) }
                            }
                        }
                    }
                }
            }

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
                        placeholder = { Text("Type a command…", color = NexTeraColors.TextMuted) },
                        singleLine = true,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = Color.White,
                            unfocusedTextColor = Color.White,
                            focusedBorderColor = Color.White,
                            unfocusedBorderColor = Color(0xFF3A3A3A),
                            cursorColor = Color.White,
                        ),
                        modifier = Modifier.weight(1f),
                    )
                    Button(
                        onClick = {
                            onRunTask()
                            showKeyboardInput = false
                        },
                        enabled = taskInput.isNotBlank(),
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) { Text("Go") }
                }
            }

            // Minimal monochrome control buttons (all >= 56dp touch targets)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 12.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RoundControlButton(
                    text = if (voiceState.isMuted) "OFF" else "MIC",
                    label = if (voiceState.isMuted) "Unmute" else "Mute",
                    borderColor = if (voiceState.isMuted) NexTeraColors.IndicatorRed else NexTeraColors.BorderSubtle,
                    onClick = onToggleMute,
                )
                RoundControlButton(
                    text = "TXT",
                    label = "Type",
                    borderColor = if (showKeyboardInput) Color.White else NexTeraColors.BorderSubtle,
                    onClick = { showKeyboardInput = !showKeyboardInput },
                )
                RoundControlButton(
                    text = "SCR",
                    label = if (voiceState.isScreenSharing) "Stop" else "Share",
                    borderColor = if (voiceState.isScreenSharing) NexTeraColors.IndicatorGreen else NexTeraColors.BorderSubtle,
                    onClick = onToggleScreenShare,
                )
                RoundControlButton(
                    text = "GDE",
                    label = if (voiceState.watchAndGuide) "Guiding" else "Guide",
                    borderColor = if (voiceState.watchAndGuide) NexTeraColors.IndicatorGreen else NexTeraColors.BorderSubtle,
                    onClick = onToggleWatchAndGuide,
                )
                RoundControlButton(
                    text = "END",
                    label = "Stop",
                    borderColor = NexTeraColors.IndicatorRed,
                    textColor = NexTeraColors.IndicatorRed,
                    onClick = onEndVoice,
                )
            }
        }
    }
}

@Composable
private fun RoundControlButton(
    text: String,
    label: String,
    borderColor: Color,
    textColor: Color = Color.White,
    onClick: () -> Unit,
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Surface(
            modifier = Modifier
                .size(56.dp)
                .clickable(onClick = onClick)
                .semantics { contentDescription = label },
            shape = CircleShape,
            color = Color(0xCC0A0A0A),
            border = BorderStroke(1.2.dp, borderColor),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Text(
                    text = text,
                    color = textColor,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 0.6.sp,
                )
            }
        }
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = label,
            color = NexTeraColors.TextSecondary,
            style = MaterialTheme.typography.labelSmall,
        )
    }
}
