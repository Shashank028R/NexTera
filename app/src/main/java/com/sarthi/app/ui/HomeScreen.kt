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
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sarthi.app.agent.PersistedTask
import com.sarthi.app.agent.StepLogKind
import com.sarthi.app.agent.TaskStatus
import com.sarthi.app.agent.TaskUiState
import com.sarthi.app.gemini.LiveConnectionState
import com.sarthi.app.voice.VoiceUiState

@Composable
fun HomeScreen(
    hasSavedKey: Boolean,
    isAccessibilityEnabled: Boolean,
    isNotificationAccessEnabled: Boolean,
    callingPermissionsGranted: Boolean,
    notificationsGranted: Boolean,
    dailyRequestCount: Int,
    dailyRequestBudget: Int,
    quotaDashboard: com.sarthi.app.gemini.QuotaDashboardState = com.sarthi.app.gemini.QuotaDashboardState(),
    onOpenAiStudioLimits: () -> Unit = {},
    voiceState: VoiceUiState,
    taskInput: String,
    userReplyInput: String,
    taskState: TaskUiState,
    latestResultCard: ResultCard?,
    pausedTask: PersistedTask?,
    onStartVoice: () -> Unit,
    onStopVoice: () -> Unit,
    onTaskInputChanged: (String) -> Unit,
    onUserReplyInputChanged: (String) -> Unit,
    onRunTask: () -> Unit,
    onStopTask: () -> Unit,
    onResumeTask: () -> Unit,
    onDiscardPausedTask: () -> Unit,
    onSubmitReply: () -> Unit,
    onClearLog: () -> Unit,
    onOpenChat: () -> Unit,
    onOpenResearch: () -> Unit,
    onOpenFiles: () -> Unit = {},
    onOpenExtras: () -> Unit,
    onCopyResult: (String) -> Unit,
    onShareResult: (String) -> Unit,
    onOpenResultLink: (String) -> Unit,
    onRetryResult: (String) -> Unit,
    onDismissResult: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenHistory: () -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
    onOpenNotificationAccessSettings: () -> Unit,
    onRequestCallingPermissions: () -> Unit,
    onRequestNotifications: () -> Unit,
) {
    val isActive = taskState.status == TaskStatus.RUNNING || taskState.status == TaskStatus.ASKING_USER
    val logScrollState = rememberScrollState()
    val missingSetup = !isAccessibilityEnabled || !notificationsGranted || !isNotificationAccessEnabled || !callingPermissionsGranted

    LaunchedEffect(taskState.logs.size) {
        logScrollState.animateScrollTo(logScrollState.maxValue)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
            // 1. Sleek Top Header with animated NexTeraLogo
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    NexTeraLogo(size = 40.dp, animated = true)
                    Column {
                        Text(
                            text = "NexTera",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                        )
                        val subtitle = when {
                            voiceState.connectionState == LiveConnectionState.CONNECTED -> "Voice connected"
                            isActive -> "Running step ${taskState.currentStep}"
                            hasSavedKey && isAccessibilityEnabled -> "Ready to assist"
                            else -> "Finish setup below"
                        }
                        Text(
                            text = subtitle,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (hasSavedKey && isAccessibilityEnabled) {
                                NexTeraColors.IndicatorGreen
                            } else {
                                NexTeraColors.TextSecondary
                            },
                        )
                    }
                }
                GlassCard(
                    cornerRadius = 10.dp,
                    borderColor = NexTeraColors.BorderSubtle,
                    onClick = onOpenSettings,
                ) {
                    Text(
                        text = "Settings",
                        style = MaterialTheme.typography.labelLarge,
                        color = NexTeraColors.TextPrimary,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    )
                }
            }

            // 2. Minimal Hero Voice Orb CTA
            HeroVoiceOrb(
                isRunning = voiceState.isRunning,
                enabled = hasSavedKey,
                onClick = if (voiceState.isRunning) onStopVoice else onStartVoice,
            )

            // 3. Compact Status & Quota Meter Strip (green/red dot indicators only)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                GlassCard(
                    modifier = Modifier.weight(1f),
                    borderColor = NexTeraColors.BorderSubtle,
                    onClick = onOpenSettings,
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("API Key", style = MaterialTheme.typography.labelSmall, color = NexTeraColors.TextSecondary)
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            StatusDot(active = hasSavedKey)
                            Text(
                                if (hasSavedKey) "Ready" else "Not set",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                                color = NexTeraColors.TextPrimary,
                            )
                        }
                    }
                }
                GlassCard(
                    modifier = Modifier.weight(1f),
                    borderColor = NexTeraColors.BorderSubtle,
                    onClick = onOpenAccessibilitySettings,
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("Access", style = MaterialTheme.typography.labelSmall, color = NexTeraColors.TextSecondary)
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            StatusDot(active = isAccessibilityEnabled)
                            Text(
                                if (isAccessibilityEnabled) "ON" else "OFF",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                                color = NexTeraColors.TextPrimary,
                            )
                        }
                    }
                }
                GlassCard(
                    modifier = Modifier.weight(1.1f),
                    borderColor = NexTeraColors.BorderSubtle,
                    onClick = onOpenExtras,
                ) {
                    val quotaRatio = if (dailyRequestBudget > 0) {
                        (dailyRequestCount.toFloat() / dailyRequestBudget.toFloat()).coerceIn(0f, 1f)
                    } else {
                        0f
                    }
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text("Quota", style = MaterialTheme.typography.labelSmall, color = NexTeraColors.TextSecondary)
                        Text(
                            "$dailyRequestCount/$dailyRequestBudget",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                            color = NexTeraColors.TextPrimary,
                        )
                        LinearProgressIndicator(
                            progress = { quotaRatio },
                            color = if (quotaRatio >= 0.85f) NexTeraColors.IndicatorRed else Color.White,
                            trackColor = Color(0xFF262626),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(4.dp)),
                        )
                    }
                }
            }

            // 3b. Live Quota Breakdown Card (honest local tracking + AI Studio real limits link)
            GlassCard(
                modifier = Modifier.fillMaxWidth(),
                borderColor = NexTeraColors.BorderSubtle,
                onClick = onOpenAiStudioLimits,
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Quotas & API health", style = MaterialTheme.typography.titleSmall, color = NexTeraColors.TextPrimary)
                        Text("AI Studio limits →", style = MaterialTheme.typography.labelSmall, color = NexTeraColors.TextSecondary)
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Text", style = MaterialTheme.typography.labelSmall, color = NexTeraColors.TextMuted)
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                StatusDot(active = quotaDashboard.text.isHealthy)
                                Text("${quotaDashboard.text.usedToday} • ${quotaDashboard.text.statusLabel}", style = MaterialTheme.typography.labelSmall, color = NexTeraColors.TextPrimary)
                            }
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Actions", style = MaterialTheme.typography.labelSmall, color = NexTeraColors.TextMuted)
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                StatusDot(active = quotaDashboard.action.isHealthy)
                                Text("${quotaDashboard.action.usedToday} • ${quotaDashboard.action.statusLabel}", style = MaterialTheme.typography.labelSmall, color = NexTeraColors.TextPrimary)
                            }
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Images", style = MaterialTheme.typography.labelSmall, color = NexTeraColors.TextMuted)
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                StatusDot(active = quotaDashboard.image.isHealthy)
                                Text("${quotaDashboard.image.usedToday} • ${quotaDashboard.image.statusLabel}", style = MaterialTheme.typography.labelSmall, color = NexTeraColors.TextPrimary)
                            }
                        }
                    }
                    quotaDashboard.latestError?.let { err ->
                        Text(
                            text = err,
                            style = MaterialTheme.typography.labelSmall,
                            color = NexTeraColors.IndicatorRed,
                        )
                    }
                    Text(
                        text = "Gemini does not expose exact remaining RPM/RPD via REST; counters track today's usage and real HTTP status. Tap to view live limits in Google AI Studio.",
                        style = MaterialTheme.typography.labelSmall,
                        color = NexTeraColors.TextMuted,
                    )
                }
            }

            // 4. Clean 2x2 Feature Hub Grid (monochrome white outlines)
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    HubTile(
                        symbol = "C",
                        title = "Chat",
                        subtitle = "Voice & text",
                        onClick = onOpenChat,
                        modifier = Modifier.weight(1f),
                    )
                    HubTile(
                        symbol = "R",
                        title = "Research",
                        subtitle = "Deep web",
                        onClick = onOpenResearch,
                        modifier = Modifier.weight(1f),
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    HubTile(
                        symbol = "E",
                        title = "Extras",
                        subtitle = "Routines & alarms",
                        onClick = onOpenExtras,
                        modifier = Modifier.weight(1f),
                    )
                    HubTile(
                        symbol = "H",
                        title = "History",
                        subtitle = "Tasks & cards",
                        onClick = onOpenHistory,
                        modifier = Modifier.weight(1f),
                    )
                }
                HubTile(
                    symbol = "F",
                    title = "Files",
                    subtitle = "Local search • PDF / DOCX / TXT • consent-gated",
                    onClick = onOpenFiles,
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            // 5. Compact Setup Permissions Card (only shown when something still needs enabling)
            AnimatedVisibility(
                visible = missingSetup,
                enter = fadeIn() + expandVertically(),
                exit = fadeOut() + shrinkVertically(),
            ) {
                GlassCard(
                    modifier = Modifier.fillMaxWidth(),
                    borderColor = NexTeraColors.BorderStrong,
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            StatusDot(active = false)
                            Text(
                                "Permissions setup",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = NexTeraColors.TextPrimary,
                            )
                        }
                        if (!isAccessibilityEnabled) {
                            Button(onClick = onOpenAccessibilitySettings, modifier = Modifier.fillMaxWidth()) {
                                Text("Enable Accessibility Service")
                            }
                        }
                        if (!notificationsGranted) {
                            OutlinedButton(onClick = onRequestNotifications, modifier = Modifier.fillMaxWidth()) {
                                Text("Enable Notifications (STOP & Reminders)")
                            }
                        }
                        if (!isNotificationAccessEnabled) {
                            OutlinedButton(onClick = onOpenNotificationAccessSettings, modifier = Modifier.fillMaxWidth()) {
                                Text("Enable Notification Access")
                            }
                        }
                        if (!callingPermissionsGranted) {
                            OutlinedButton(onClick = onRequestCallingPermissions, modifier = Modifier.fillMaxWidth()) {
                                Text("Enable Calling (Contacts & Phone)")
                            }
                        }
                    }
                }
            }

            // 6. Paused task banner
            AnimatedVisibility(
                visible = pausedTask != null && !isActive,
                enter = fadeIn() + expandVertically(),
                exit = fadeOut() + shrinkVertically(),
            ) {
                pausedTask?.let { paused ->
                    GlassCard(
                        modifier = Modifier.fillMaxWidth(),
                        borderColor = NexTeraColors.BorderStrong,
                        backgroundColor = NexTeraColors.SurfaceCard,
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                StatusDot(active = true)
                                Text("Paused task ready", style = MaterialTheme.typography.titleSmall, color = NexTeraColors.TextPrimary)
                            }
                            Text(paused.goal, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, color = NexTeraColors.TextPrimary)
                            paused.pauseReason?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = NexTeraColors.TextSecondary) }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Button(
                                    onClick = onResumeTask,
                                    enabled = hasSavedKey && isAccessibilityEnabled,
                                    modifier = Modifier.weight(1f),
                                ) { Text("Resume") }
                                OutlinedButton(
                                    onClick = onDiscardPausedTask,
                                    modifier = Modifier.weight(1f),
                                ) { Text("Discard") }
                            }
                        }
                    }
                }
            }

            // 7. Quick Task Command Card
            GlassCard(
                modifier = Modifier.fillMaxWidth(),
                borderColor = NexTeraColors.BorderSubtle,
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Quick command", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = NexTeraColors.TextPrimary)
                        Text(
                            "Step ${taskState.currentStep}/30 • ${taskState.status.name}",
                            style = MaterialTheme.typography.labelSmall,
                            color = NexTeraColors.TextSecondary,
                        )
                    }
                    OutlinedTextField(
                        value = taskInput,
                        onValueChange = onTaskInputChanged,
                        placeholder = { Text("e.g., open YouTube, search weather…", color = NexTeraColors.TextMuted) },
                        enabled = !isActive,
                        maxLines = 2,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = Color.White,
                            unfocusedTextColor = Color.White,
                            focusedBorderColor = Color.White,
                            unfocusedBorderColor = Color(0xFF3A3A3A),
                            cursorColor = Color.White,
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Button(
                            onClick = onRunTask,
                            enabled = !isActive && hasSavedKey && isAccessibilityEnabled && taskInput.isNotBlank(),
                            modifier = Modifier.weight(1f),
                        ) { Text("Run task") }
                        if (isActive) {
                            Button(
                                onClick = onStopTask,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = NexTeraColors.IndicatorRed,
                                    contentColor = Color.White,
                                ),
                                modifier = Modifier.weight(1f),
                            ) { Text("STOP") }
                        }
                    }
                }
            }

            // 8. Ask-user prompt
            AnimatedVisibility(visible = taskState.status == TaskStatus.ASKING_USER && taskState.pendingQuestion != null) {
                GlassCard(
                    modifier = Modifier.fillMaxWidth(),
                    borderColor = NexTeraColors.BorderStrong,
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text("NexTera asks:", style = MaterialTheme.typography.titleSmall, color = NexTeraColors.TextPrimary)
                        Text(taskState.pendingQuestion.orEmpty(), style = MaterialTheme.typography.bodyMedium, color = NexTeraColors.TextSecondary)
                        OutlinedTextField(
                            value = userReplyInput,
                            onValueChange = onUserReplyInputChanged,
                            placeholder = { Text("Type your answer…") },
                            singleLine = true,
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedTextColor = Color.White,
                                unfocusedTextColor = Color.White,
                                focusedBorderColor = Color.White,
                                unfocusedBorderColor = Color(0xFF3A3A3A),
                                cursorColor = Color.White,
                            ),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Button(onClick = onSubmitReply, enabled = userReplyInput.isNotBlank(), modifier = Modifier.fillMaxWidth()) {
                            Text("Reply")
                        }
                    }
                }
            }

            // 9. Latest Result Card
            AnimatedVisibility(
                visible = latestResultCard != null,
                enter = fadeIn() + expandVertically(),
                exit = fadeOut() + shrinkVertically(),
            ) {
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
            }

            // 10. Live step log (compact monochrome)
            AnimatedVisibility(visible = taskState.logs.isNotEmpty()) {
                GlassCard(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("Live activity", style = MaterialTheme.typography.titleSmall, color = NexTeraColors.TextPrimary)
                            if (!isActive) {
                                TextButton(onClick = onClearLog) { Text("Clear", color = NexTeraColors.TextSecondary) }
                            }
                        }
                        Spacer(modifier = Modifier.height(4.dp))
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 220.dp)
                                .verticalScroll(logScrollState),
                            verticalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            for (entry in taskState.logs) {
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
                }
            }
        }
    }

@Composable
private fun StatusDot(active: Boolean) {
    Box(
        modifier = Modifier
            .size(8.dp)
            .clip(CircleShape)
            .background(if (active) NexTeraColors.IndicatorGreen else NexTeraColors.IndicatorRed),
    )
}

@Composable
private fun HeroVoiceOrb(
    isRunning: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val pressScale by animateFloatAsState(
        targetValue = if (pressed && enabled) 0.94f else 1f,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow, dampingRatio = Spring.DampingRatioNoBouncy),
        label = "orbPress",
    )
    val infinite = rememberInfiniteTransition(label = "heroOrb")
    val ring1 by infinite.animateFloat(
        initialValue = 0.76f,
        targetValue = 1.02f,
        animationSpec = infiniteRepeatable(tween(2600, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "ring1",
    )
    val ring2 by infinite.animateFloat(
        initialValue = 0.94f,
        targetValue = 0.80f,
        animationSpec = infiniteRepeatable(tween(2100, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "ring2",
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier
                .size(164.dp)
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
                modifier = Modifier.size(102.dp),
                shape = CircleShape,
                color = Color(0xEE080808),
                border = androidx.compose.foundation.BorderStroke(
                    width = 1.5.dp,
                    color = when {
                        isRunning -> NexTeraColors.IndicatorRed
                        enabled -> Color.White.copy(alpha = 0.85f)
                        else -> Color.White.copy(alpha = 0.22f)
                    },
                ),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        StatusDot(active = isRunning || enabled)
                        Text(
                            text = if (isRunning) "STOP" else "VOICE",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = if (enabled) Color.White else NexTeraColors.TextMuted,
                            letterSpacing = 1.4.sp,
                        )
                    }
                }
            }
        }
        Text(
            text = if (enabled) {
                "Tap to start or stop live voice"
            } else {
                "Add your Gemini API key in Settings to begin"
            },
            style = MaterialTheme.typography.bodySmall,
            color = NexTeraColors.TextSecondary,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun HubTile(
    symbol: String,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    GlassCard(
        modifier = modifier,
        borderColor = NexTeraColors.BorderSubtle,
        backgroundColor = NexTeraColors.SurfaceCard,
        cornerRadius = 14.dp,
        onClick = onClick,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Surface(
                modifier = Modifier.size(36.dp),
                shape = RoundedCornerShape(10.dp),
                color = Color(0xFF121212),
                border = androidx.compose.foundation.BorderStroke(1.dp, NexTeraColors.BorderSubtle),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(
                        text = symbol,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White,
                    )
                }
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Medium,
                    color = NexTeraColors.TextPrimary,
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = NexTeraColors.TextSecondary,
                )
            }
        }
    }
}
