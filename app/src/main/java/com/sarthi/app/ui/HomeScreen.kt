package com.sarthi.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.sarthi.app.agent.PersistedTask
import com.sarthi.app.agent.StepLogKind
import com.sarthi.app.agent.TaskStatus
import com.sarthi.app.agent.TaskUiState
import com.sarthi.app.gemini.LiveConnectionState
import com.sarthi.app.voice.VoiceUiState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    hasSavedKey: Boolean,
    isAccessibilityEnabled: Boolean,
    isNotificationAccessEnabled: Boolean,
    callingPermissionsGranted: Boolean,
    notificationsGranted: Boolean,
    dailyRequestCount: Int,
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

    LaunchedEffect(taskState.logs.size) {
        logScrollState.animateScrollTo(logScrollState.maxValue)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("NexTera") },
                actions = {
                    TextButton(onClick = onOpenChat) {
                        Text("Chat")
                    }
                    TextButton(onClick = onOpenResearch) {
                        Text("Research")
                    }
                    TextButton(onClick = onOpenHistory) {
                        Text("History")
                    }
                    TextButton(onClick = onOpenSettings) {
                        Text("Settings")
                    }
                },
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // Compact status strip
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Card(
                    modifier = Modifier.weight(1f),
                    colors = CardDefaults.cardColors(
                        containerColor = if (hasSavedKey) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceVariant
                        },
                    ),
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text("API Key", style = MaterialTheme.typography.labelMedium)
                        Text(
                            if (hasSavedKey) "Saved" else "Not set",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }
                Card(
                    modifier = Modifier.weight(1f),
                    colors = CardDefaults.cardColors(
                        containerColor = if (isAccessibilityEnabled) {
                            MaterialTheme.colorScheme.secondaryContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceVariant
                        },
                    ),
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text("Accessibility", style = MaterialTheme.typography.labelMedium)
                        Text(
                            if (isAccessibilityEnabled) "ON" else "OFF",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }
                Card(
                    modifier = Modifier.weight(1f),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant,
                    ),
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text("Requests", style = MaterialTheme.typography.labelMedium)
                        Text(
                            "$dailyRequestCount today",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }
            }

            if (!isAccessibilityEnabled || !notificationsGranted) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (!isAccessibilityEnabled) {
                            Text(
                                "Enable Accessibility so NexTera can read the screen and act.",
                                style = MaterialTheme.typography.bodySmall,
                            )
                            Text(
                                "If greyed out: Settings > Apps > NexTera > menu > Allow restricted settings.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Button(
                                onClick = onOpenAccessibilitySettings,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text("Open Accessibility Settings")
                            }
                        }
                        if (!notificationsGranted) {
                            OutlinedButton(
                                onClick = onRequestNotifications,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text("Enable STOP Notification")
                            }
                        }
                    }
                }
            } else {
                OutlinedButton(
                    onClick = onOpenAccessibilitySettings,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Manage Accessibility Settings")
                }
            }

            OutlinedButton(
                onClick = onOpenNotificationAccessSettings,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    if (isNotificationAccessEnabled) {
                        "Notification Access: ON (Manage)"
                    } else {
                        "Enable Notification Access (Read Notifications)"
                    },
                )
            }

            if (!callingPermissionsGranted) {
                OutlinedButton(
                    onClick = onRequestCallingPermissions,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Enable Calling (Contacts & Phone)")
                }
            }

            // Live voice card
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = if (voiceState.connectionState == LiveConnectionState.CONNECTED) {
                        MaterialTheme.colorScheme.secondaryContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceVariant
                    },
                ),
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
                        Text("Live voice (Hindi / English)", style = MaterialTheme.typography.titleSmall)
                        Text(
                            text = voiceState.connectionState.name +
                                if (voiceState.hasResumptionHandle) " • Resumable" else "",
                            style = MaterialTheme.typography.labelSmall,
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Button(
                            onClick = onStartVoice,
                            enabled = !voiceState.isRunning && hasSavedKey,
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("Start Voice")
                        }
                        Button(
                            onClick = onStopVoice,
                            enabled = voiceState.isRunning,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.error,
                                contentColor = MaterialTheme.colorScheme.onError,
                            ),
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("Stop Voice")
                        }
                    }
                    voiceState.errorMessage?.let { err ->
                        Text(err, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                    if (voiceState.lastUserTranscript.isNotBlank()) {
                        Text("You: ${voiceState.lastUserTranscript}", style = MaterialTheme.typography.bodySmall)
                    }
                    if (voiceState.lastModelTranscript.isNotBlank()) {
                        Text(
                            "NexTera: ${voiceState.lastModelTranscript}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    if (voiceState.transcriptLog.isNotEmpty()) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 140.dp)
                                .verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            voiceState.transcriptLog.takeLast(6).forEach { entry ->
                                Text(
                                    text = "${entry.speaker}: ${entry.text}",
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                        }
                    }
                    Text(
                        text = "Model: ${voiceState.activeModel} • Voice \"yes\" never approves safety cards.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            // Paused / resumable task banner (persisted across restarts)
            if (pausedTask != null && !isActive) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer),
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text("Paused task ready to resume", style = MaterialTheme.typography.titleSmall)
                        Text(pausedTask.goal, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                        pausedTask.pauseReason?.let { reason ->
                            Text(reason, style = MaterialTheme.typography.bodySmall)
                        }
                        if (pausedTask.subtasks.isNotEmpty()) {
                            Text(
                                "Subtask ${pausedTask.currentSubtaskIndex + 1}/${pausedTask.subtasks.size} • Step ${pausedTask.currentStep}",
                                style = MaterialTheme.typography.labelSmall,
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Button(
                                onClick = onResumeTask,
                                enabled = hasSavedKey && isAccessibilityEnabled,
                                modifier = Modifier.weight(1f),
                            ) {
                                Text("Resume")
                            }
                            OutlinedButton(
                                onClick = onDiscardPausedTask,
                                modifier = Modifier.weight(1f),
                            ) {
                                Text("Discard")
                            }
                        }
                    }
                }
            }

            // Text agent command input
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text("Task command", style = MaterialTheme.typography.titleSmall)
                    OutlinedTextField(
                        value = taskInput,
                        onValueChange = onTaskInputChanged,
                        placeholder = { Text("e.g., open YouTube, turn on dark theme") },
                        enabled = !isActive,
                        maxLines = 3,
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
                        ) {
                            Text("Run")
                        }
                        Button(
                            onClick = onStopTask,
                            enabled = isActive,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.error,
                                contentColor = MaterialTheme.colorScheme.onError,
                            ),
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("Stop")
                        }
                    }
                    Text(
                        text = "Model: ${taskState.activeModel} • Step ${taskState.currentStep}/30 • ${taskState.status.name}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            // Agent question card (when ask_user is called)
            if (taskState.status == TaskStatus.ASKING_USER && taskState.pendingQuestion != null) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer),
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text("NexTera asks:", style = MaterialTheme.typography.titleSmall)
                        Text(taskState.pendingQuestion, style = MaterialTheme.typography.bodyMedium)
                        OutlinedTextField(
                            value = userReplyInput,
                            onValueChange = onUserReplyInputChanged,
                            placeholder = { Text("Type your answer…") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Button(
                            onClick = onSubmitReply,
                            enabled = userReplyInput.isNotBlank(),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("Reply")
                        }
                    }
                }
            }

            // Structured Result Card (latest task summary, answer with sources, list, table, error)
            if (latestResultCard != null) {
                ResultCardView(
                    card = latestResultCard,
                    onCopy = onCopyResult,
                    onShare = onShareResult,
                    onOpenLink = onOpenResultLink,
                    onRetry = onRetryResult,
                    onDismiss = onDismissResult,
                )
            }

            // Live step log
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Live step log", style = MaterialTheme.typography.titleSmall)
                        if (taskState.logs.isNotEmpty() && !isActive) {
                            TextButton(onClick = onClearLog) {
                                Text("Clear")
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    if (taskState.logs.isEmpty()) {
                        Text(
                            text = "Enter a command above and tap Run to watch each step live.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 280.dp)
                                .verticalScroll(logScrollState),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            for (entry in taskState.logs) {
                                val prefix = if (entry.step > 0) "[${entry.step}] " else ""
                                val color = when (entry.kind) {
                                    StepLogKind.ERROR -> MaterialTheme.colorScheme.error
                                    StepLogKind.SAFETY -> MaterialTheme.colorScheme.tertiary
                                    StepLogKind.RATE_LIMIT -> MaterialTheme.colorScheme.secondary
                                    StepLogKind.DONE -> MaterialTheme.colorScheme.primary
                                    else -> MaterialTheme.colorScheme.onSurface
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
}
