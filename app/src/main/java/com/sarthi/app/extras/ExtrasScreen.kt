package com.sarthi.app.extras

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.sarthi.app.gemini.QuotaLevel
import com.sarthi.app.gemini.QuotaMeterHelper
import com.sarthi.app.ui.NexTeraColors
import com.sarthi.app.ui.NexTeraFrostedTopBar
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class ExtrasSection {
    ALL,
    ROUTINES,
    REMINDERS,
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ExtrasScreen(
    uiState: ExtrasUiState,
    dailyRequestCount: Int,
    dailyBudget: Int,
    section: ExtrasSection = ExtrasSection.ALL,
    onBudgetInputChanged: (String) -> Unit,
    onSaveBudget: () -> Unit,
    onSummarizeNotifications: () -> Unit,
    onCopyText: (String) -> Unit,
    onRoutineNameChanged: (String) -> Unit,
    onRoutineTriggerChanged: (String) -> Unit,
    onRoutineGoalChanged: (String) -> Unit,
    onAddRoutine: () -> Unit,
    onEditRoutine: (RoutineItem) -> Unit = {},
    onCancelEditRoutine: () -> Unit = {},
    onRunRoutine: (String) -> Unit,
    onDeleteRoutine: (String) -> Unit,
    activeTaskNotice: String? = null,
    onReminderTitleChanged: (String) -> Unit,
    onAddReminder: (Long) -> Unit,
    onDeleteReminder: (String) -> Unit,
    onBack: () -> Unit,
) {
    val snackbarHostState = remember { SnackbarHostState() }
    val formatter = remember { SimpleDateFormat("dd MMM, HH:mm", Locale.getDefault()) }
    val quotaFraction = QuotaMeterHelper.fraction(dailyRequestCount, dailyBudget)
    val quotaLevel = QuotaMeterHelper.level(dailyRequestCount, dailyBudget)

    LaunchedEffect(uiState.notice) {
        val note = uiState.notice
        if (!note.isNullOrBlank()) snackbarHostState.showSnackbar(note)
    }

    Scaffold(
        containerColor = Color.Transparent,
        topBar = {
            NexTeraFrostedTopBar(
                title = when (section) {
                    ExtrasSection.ROUTINES -> "Routines"
                    ExtrasSection.REMINDERS -> "Reminders"
                    ExtrasSection.ALL -> "Extras"
                },
                onBack = onBack,
            )
        },
        snackbarHost = {
            SnackbarHost(hostState = snackbarHostState) { data ->
                Snackbar(
                    snackbarData = data,
                    containerColor = Color(0xFF1A1A1A),
                    contentColor = Color.White,
                    actionColor = Color.White,
                )
            }
        },
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .imePadding()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            activeTaskNotice?.let { status ->
                item {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = NexTeraColors.SurfaceCard,
                        border = BorderStroke(1.dp, NexTeraColors.BorderSubtle),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(status, style = MaterialTheme.typography.bodySmall, color = Color.White, modifier = Modifier.padding(12.dp))
                    }
                }
            }

            if (section == ExtrasSection.ALL) {
                item {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = NexTeraColors.SurfaceCard,
                        border = BorderStroke(1.dp, NexTeraColors.BorderSubtle),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("Daily API quota", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = Color.White)
                            Text(
                                "$dailyRequestCount / $dailyBudget requests (${(quotaFraction * 100).toInt()}%)",
                                style = MaterialTheme.typography.bodyMedium,
                                color = NexTeraColors.TextSecondary,
                            )
                            LinearProgressIndicator(
                                progress = { quotaFraction },
                                color = when (quotaLevel) {
                                    QuotaLevel.CRITICAL -> NexTeraColors.IndicatorRed
                                    QuotaLevel.WARNING -> Color(0xFFE5A93C)
                                    QuotaLevel.NORMAL -> Color.White
                                },
                                trackColor = Color(0xFF262626),
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                OutlinedTextField(
                                    value = uiState.budgetInput,
                                    onValueChange = onBudgetInputChanged,
                                    label = { Text("Limit") },
                                    singleLine = true,
                                    shape = RoundedCornerShape(14.dp),
                                    modifier = Modifier.weight(1f),
                                )
                                Button(
                                    onClick = onSaveBudget,
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) { Text("Save", maxLines = 1, softWrap = false) }
                            }
                        }
                    }
                }
            }

            if (section == ExtrasSection.ALL || section == ExtrasSection.ROUTINES) {
                item {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = NexTeraColors.SurfaceCard,
                        border = BorderStroke(1.dp, NexTeraColors.BorderSubtle),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text("Notification summary", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = Color.White)
                            Text(
                                "Read-only summary. Excludes OTP/PIN codes and blocked banking apps.",
                                style = MaterialTheme.typography.bodySmall,
                                color = NexTeraColors.TextSecondary,
                            )
                            Button(
                                onClick = onSummarizeNotifications,
                                enabled = !uiState.isSummarizingNotifs,
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                if (uiState.isSummarizingNotifs) {
                                    CircularProgressIndicator(strokeWidth = 2.dp, color = Color.Black, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(8.dp))
                                    Text("Working…", maxLines = 1, softWrap = false)
                                } else {
                                    Text("Summarize", maxLines = 1, softWrap = false)
                                }
                            }
                            uiState.notifSummaryText?.let { summary ->
                                Text(summary, style = MaterialTheme.typography.bodyMedium, color = Color.White)
                                OutlinedButton(
                                    onClick = { onCopyText(summary) },
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) { Text("Copy", maxLines = 1, softWrap = false) }
                            }
                        }
                    }
                }

                item {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = NexTeraColors.SurfaceCard,
                        border = BorderStroke(1.dp, NexTeraColors.BorderSubtle),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text(
                                if (uiState.editingRoutineId != null) "Edit routine" else "New routine",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = Color.White,
                            )
                            Text(
                                "Matches exact trigger phrase. Risky steps still require approval.",
                                style = MaterialTheme.typography.bodySmall,
                                color = NexTeraColors.TextSecondary,
                            )
                            OutlinedTextField(
                                value = uiState.routineNameInput,
                                onValueChange = onRoutineNameChanged,
                                label = { Text("Name") },
                                singleLine = true,
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier.fillMaxWidth(),
                            )
                            OutlinedTextField(
                                value = uiState.routineTriggerInput,
                                onValueChange = onRoutineTriggerChanged,
                                label = { Text("Trigger phrase") },
                                singleLine = true,
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier.fillMaxWidth(),
                            )
                            OutlinedTextField(
                                value = uiState.routineGoalInput,
                                onValueChange = onRoutineGoalChanged,
                                label = { Text("Command") },
                                maxLines = 3,
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier.fillMaxWidth(),
                            )
                            FlowRow(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Button(
                                    onClick = onAddRoutine,
                                    enabled = uiState.routineNameInput.isNotBlank() && uiState.routineGoalInput.isNotBlank(),
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) {
                                    Text(
                                        if (uiState.editingRoutineId != null) "Update" else "Save",
                                        maxLines = 1,
                                        softWrap = false,
                                    )
                                }
                                if (uiState.editingRoutineId != null) {
                                    OutlinedButton(
                                        onClick = onCancelEditRoutine,
                                        modifier = Modifier.heightIn(min = 48.dp),
                                    ) { Text("Cancel", maxLines = 1, softWrap = false) }
                                }
                            }
                        }
                    }
                }
                items(uiState.routines, key = { it.id }) { routine ->
                    var showMenu by remember { mutableStateOf(false) }
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = NexTeraColors.SurfaceCard,
                        border = BorderStroke(1.dp, NexTeraColors.BorderSubtle),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                routine.name,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = Color.White,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                "Trigger: \"${routine.triggerPhrase}\"",
                                style = MaterialTheme.typography.labelSmall,
                                color = NexTeraColors.TextSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                routine.goal,
                                style = MaterialTheme.typography.bodySmall,
                                color = NexTeraColors.TextSecondary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            FlowRow(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Button(
                                    onClick = { onRunRoutine(routine.goal) },
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) { Text("Run", maxLines = 1, softWrap = false) }
                                OutlinedButton(
                                    onClick = { onEditRoutine(routine) },
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) { Text("Edit", maxLines = 1, softWrap = false) }
                                Box {
                                    OutlinedButton(
                                        onClick = { showMenu = true },
                                        modifier = Modifier.heightIn(min = 48.dp),
                                    ) { Text("More", maxLines = 1, softWrap = false) }
                                    DropdownMenu(
                                        expanded = showMenu,
                                        onDismissRequest = { showMenu = false },
                                        modifier = Modifier.background(Color(0xF5141414)),
                                    ) {
                                        DropdownMenuItem(
                                            text = { Text("Delete", color = NexTeraColors.IndicatorRed) },
                                            onClick = {
                                                showMenu = false
                                                onDeleteRoutine(routine.id)
                                            },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (section == ExtrasSection.ALL || section == ExtrasSection.REMINDERS) {
                item {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = NexTeraColors.SurfaceCard,
                        border = BorderStroke(1.dp, NexTeraColors.BorderSubtle),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text("New reminder", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = Color.White)
                            Text(
                                "Unattended reminders only show a notification — never risky actions.",
                                style = MaterialTheme.typography.bodySmall,
                                color = NexTeraColors.TextSecondary,
                            )
                            OutlinedTextField(
                                value = uiState.reminderTitleInput,
                                onValueChange = onReminderTitleChanged,
                                label = { Text("Reminder") },
                                singleLine = true,
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier.fillMaxWidth(),
                            )
                            FlowRow(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                for ((label, ms) in listOf(
                                    "+5m" to 5 * 60_000L,
                                    "+15m" to 15 * 60_000L,
                                    "+1h" to 60 * 60_000L,
                                    "+24h" to 24 * 60 * 60_000L,
                                )) {
                                    OutlinedButton(
                                        onClick = { onAddReminder(ms) },
                                        enabled = uiState.reminderTitleInput.isNotBlank(),
                                        modifier = Modifier.heightIn(min = 48.dp),
                                    ) {
                                        Text(label, maxLines = 1, softWrap = false)
                                    }
                                }
                            }
                        }
                    }
                }
                items(uiState.reminders, key = { it.id }) { reminder ->
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = NexTeraColors.SurfaceCard,
                        border = BorderStroke(1.dp, NexTeraColors.BorderSubtle),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = (if (reminder.isCompleted) "✓ " else "") + reminder.title,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium,
                                    color = Color.White,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    formatter.format(Date(reminder.triggerAtMs)),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = NexTeraColors.TextSecondary,
                                )
                            }
                            TextButton(
                                onClick = { onDeleteReminder(reminder.id) },
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Text("Delete", color = NexTeraColors.IndicatorRed, maxLines = 1, softWrap = false)
                            }
                        }
                    }
                }
            }
        }
    }
}
