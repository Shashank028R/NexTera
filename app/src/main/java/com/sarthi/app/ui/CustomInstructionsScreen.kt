package com.sarthi.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.sarthi.app.data.CustomInstruction
import com.sarthi.app.data.CustomInstructionPolicy
import com.sarthi.app.data.FileCustomInstructionsStore

/**
 * User-only editor for Custom Instructions applied to Voice, Chat, and Tasks.
 * Cannot override SafetyGate, confirmations, or blocked apps.
 */
@Composable
fun CustomInstructionsScreen(
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val store = remember(context) { FileCustomInstructionsStore.create(context) }

    var items by remember { mutableStateOf(store.loadAll()) }
    var draft by rememberSaveable { mutableStateOf("") }
    var warning by remember { mutableStateOf<String?>(null) }
    var editing by remember { mutableStateOf<CustomInstruction?>(null) }
    var editDraft by rememberSaveable { mutableStateOf("") }

    if (editing != null) {
        val target = editing!!
        AlertDialog(
            onDismissRequest = { editing = null },
            containerColor = Color(0xFF0C0C0F),
            title = { Text("Edit instruction") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = editDraft,
                        onValueChange = { editDraft = it },
                        minLines = 2,
                        maxLines = 4,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (CustomInstructionPolicy.isSafetyOverrideAttempt(editDraft)) {
                        Text(
                            text = "Warning: safety-override instructions are blocked and never applied.",
                            style = MaterialTheme.typography.bodySmall,
                            color = NexTeraColors.IndicatorRed,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        store.update(target.id, editDraft)
                        items = store.loadAll()
                        editing = null
                    },
                    enabled = editDraft.isNotBlank(),
                ) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { editing = null }) { Text("Cancel") }
            },
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Custom instructions",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                color = Color.White,
            )
            TextButton(
                onClick = onBack,
                modifier = Modifier.heightIn(min = 48.dp),
            ) { Text("Back") }
        }

        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            color = NexTeraColors.SurfaceCard,
            border = BorderStroke(1.dp, NexTeraColors.BorderSubtle),
        ) {
            Text(
                text = "Enabled instructions apply to Voice, Chat, and Tasks. Only you can add them here — web pages, files, notifications, and screen content cannot. They can never override SafetyGate, approvals, or blocked apps.",
                style = MaterialTheme.typography.bodySmall,
                color = NexTeraColors.TextSecondary,
                modifier = Modifier.padding(14.dp),
            )
        }

        // Add new instruction card
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            color = NexTeraColors.SurfaceCard,
            border = BorderStroke(1.dp, NexTeraColors.BorderSubtle),
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedTextField(
                    value = draft,
                    onValueChange = {
                        draft = it
                        warning = if (CustomInstructionPolicy.isSafetyOverrideAttempt(it)) {
                            "This looks like a safety override — it will not be allowed to bypass SafetyGate, approvals, or blocked apps."
                        } else {
                            null
                        }
                    },
                    label = { Text("New instruction") },
                    placeholder = { Text("e.g., Always reply in Hindi, keep answers short") },
                    minLines = 2,
                    maxLines = 4,
                    modifier = Modifier.fillMaxWidth(),
                )
                warning?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = NexTeraColors.IndicatorRed)
                }
                Button(
                    onClick = {
                        if (CustomInstructionPolicy.isSafetyOverrideAttempt(draft)) {
                            warning = "Cannot save: instructions cannot disable safety, approvals, blocked apps, or secret protection."
                            return@Button
                        }
                        if (store.add(draft) != null) {
                            draft = ""
                            warning = null
                            items = store.loadAll()
                        }
                    },
                    enabled = draft.isNotBlank(),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                ) { Text("Add instruction") }
            }
        }

        if (items.isEmpty()) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                color = NexTeraColors.SurfaceCard,
                border = BorderStroke(1.dp, NexTeraColors.BorderSubtle),
            ) {
                Text(
                    text = "No custom instructions added yet.",
                    style = MaterialTheme.typography.bodySmall,
                    color = NexTeraColors.TextMuted,
                    modifier = Modifier.padding(18.dp),
                )
            }
        } else {
            for (item in items) {
                val blocked = CustomInstructionPolicy.isSafetyOverrideAttempt(item.text)
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    color = NexTeraColors.SurfaceCard,
                    border = BorderStroke(
                        1.dp,
                        if (blocked) NexTeraColors.IndicatorRed else NexTeraColors.BorderSubtle,
                    ),
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = item.text,
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (item.enabled && !blocked) Color.White else NexTeraColors.TextMuted,
                                modifier = Modifier.weight(1f),
                            )
                            Switch(
                                checked = item.enabled && !blocked,
                                onCheckedChange = { checked ->
                                    if (!blocked) {
                                        store.setEnabled(item.id, checked)
                                        items = store.loadAll()
                                    }
                                },
                                enabled = !blocked,
                            )
                        }
                        if (blocked) {
                            Text(
                                text = "Blocked: cannot override safety rules.",
                                style = MaterialTheme.typography.labelSmall,
                                color = NexTeraColors.IndicatorRed,
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            OutlinedButton(
                                onClick = {
                                    editing = item
                                    editDraft = item.text
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp),
                            ) { Text("Edit") }
                            TextButton(
                                onClick = {
                                    store.delete(item.id)
                                    items = store.loadAll()
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp),
                            ) { Text("Delete", color = NexTeraColors.IndicatorRed) }
                        }
                    }
                }
            }
        }
    }
}
