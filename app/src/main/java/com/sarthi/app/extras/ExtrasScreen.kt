package com.sarthi.app.extras

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.ui.graphics.Color
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.sarthi.app.gemini.QuotaLevel
import com.sarthi.app.gemini.QuotaMeterHelper
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class ExtrasSection {
    ALL,
    ROUTINES,
    REMINDERS,
}

@OptIn(ExperimentalMaterial3Api::class)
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
    val formatter = remember { SimpleDateFormat("dd MMM, HH:mm", Locale.getDefault()) }
    val quotaFraction = QuotaMeterHelper.fraction(dailyRequestCount, dailyBudget)
    val quotaLevel = QuotaMeterHelper.level(dailyRequestCount, dailyBudget)

    Scaffold(
        containerColor = Color.Transparent,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color(0xBB000000),
                    scrolledContainerColor = Color(0xEE000000),
                ),
                title = {
                    Text(
                        when (section) {
                            ExtrasSection.ROUTINES -> "Routines"
                            ExtrasSection.REMINDERS -> "Reminders"
                            ExtrasSection.ALL -> "Extras"
                        },
                    )
                },
                navigationIcon = { TextButton(onClick = onBack) { Text("Back") } },
            )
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
            uiState.notice?.let { note ->
                item {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(note, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(12.dp))
                    }
                }
            }
            activeTaskNotice?.let { status ->
                item {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(status, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(12.dp))
                    }
                }
            }

            // 1. Quota meter (shown when viewing ALL)
            if (section == ExtrasSection.ALL) {
            item {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Daily API quota meter", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        Text(
                            "$dailyRequestCount / $dailyBudget requests today (${(quotaFraction * 100).toInt()}%)",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        LinearProgressIndicator(
                            progress = { quotaFraction },
                            color = when (quotaLevel) {
                                QuotaLevel.CRITICAL -> MaterialTheme.colorScheme.error
                                QuotaLevel.WARNING -> MaterialTheme.colorScheme.tertiary
                                QuotaLevel.NORMAL -> MaterialTheme.colorScheme.primary
                            },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            OutlinedTextField(
                                value = uiState.budgetInput,
                                onValueChange = onBudgetInputChanged,
                                label = { Text("Daily limit") },
                                singleLine = true,
                                modifier = Modifier.weight(1f),
                            )
                            Button(onClick = onSaveBudget) { Text("Save") }
                        }
                    }
                }
            }
            }

            // 2. One-tap notification summary (excludes OTPs & banking)
            if (section == ExtrasSection.ALL || section == ExtrasSection.ROUTINES) {
            item {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Notification summary", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        Text(
                            "Opt-in read-only summary. Automatically excludes OTP/PIN codes and banking/UPI/password apps.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Button(
                            onClick = onSummarizeNotifications,
                            enabled = !uiState.isSummarizingNotifs,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(if (uiState.isSummarizingNotifs) "Summarizing…" else "Summarize active notifications")
                        }
                        uiState.notifSummaryText?.let { summary ->
                            Text(summary, style = MaterialTheme.typography.bodyMedium)
                            TextButton(onClick = { onCopyText(summary) }) { Text("Copy summary") }
                        }
                    }
                }
            }

            // 3. Saved routines
            item {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            if (uiState.editingRoutineId != null) "Edit routine" else "Saved routines",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            "Matches the exact command phrase (case-insensitive, punctuation ignored). Risky steps still require approval.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        OutlinedTextField(
                            value = uiState.routineNameInput,
                            onValueChange = onRoutineNameChanged,
                            label = { Text("Routine name (e.g., Good morning)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = uiState.routineTriggerInput,
                            onValueChange = onRoutineTriggerChanged,
                            label = { Text("Exact trigger phrase (optional)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = uiState.routineGoalInput,
                            onValueChange = onRoutineGoalChanged,
                            label = { Text("Command to run") },
                            maxLines = 2,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            if (uiState.editingRoutineId != null) {
                                OutlinedButton(
                                    onClick = onCancelEditRoutine,
                                    modifier = Modifier.weight(1f),
                                ) { Text("Cancel") }
                            }
                            Button(
                                onClick = onAddRoutine,
                                enabled = uiState.routineNameInput.isNotBlank() && uiState.routineGoalInput.isNotBlank(),
                                modifier = Modifier.weight(1f),
                            ) { Text(if (uiState.editingRoutineId != null) "Save changes" else "Save routine") }
                        }
                    }
                }
            }
            items(uiState.routines, key = { it.id }) { routine ->
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            routine.name,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            "Trigger: \"${routine.triggerPhrase}\"",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            routine.goal,
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End,
                        ) {
                            TextButton(onClick = { onRunRoutine(routine.goal) }) { Text("Run") }
                            TextButton(onClick = { onEditRoutine(routine) }) { Text("Edit") }
                            TextButton(onClick = { onDeleteRoutine(routine.id) }) {
                                Text("Del", color = MaterialTheme.colorScheme.error)
                            }
                        }
                    }
                }
            }
            }

            // 4. Reminders & scheduled tasks
            if (section == ExtrasSection.ALL || section == ExtrasSection.REMINDERS) {
            item {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Reminders", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        Text(
                            "Safety: Unattended reminders only show a notification — they never perform risky actions.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        OutlinedTextField(
                            value = uiState.reminderTitleInput,
                            onValueChange = onReminderTitleChanged,
                            label = { Text("Reminder text") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            for ((label, ms) in listOf(
                                "+5m" to 5 * 60_000L,
                                "+15m" to 15 * 60_000L,
                                "+1h" to 60 * 60_000L,
                                "+24h" to 24 * 60 * 60_000L,
                            )) {
                                OutlinedButton(
                                    onClick = { onAddReminder(ms) },
                                    enabled = uiState.reminderTitleInput.isNotBlank(),
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Text(label, style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                    }
                }
            }
            items(uiState.reminders, key = { it.id }) { reminder ->
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = (if (reminder.isCompleted) "✓ " else "") + reminder.title,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                            )
                            Text(
                                formatter.format(Date(reminder.triggerAtMs)),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        TextButton(onClick = { onDeleteReminder(reminder.id) }) {
                            Text("Del", color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }
            }
        }
    }
}
