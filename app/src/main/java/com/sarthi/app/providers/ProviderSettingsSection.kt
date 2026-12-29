package com.sarthi.app.providers

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.sarthi.app.ui.NexTeraColors

/**
 * Monochrome Phase 18 Key Manager & per-job model picker for SettingsScreen.
 * Shows ONLY last 4 characters of every key; never displays or logs plaintext secrets.
 */
@Composable
fun ProviderSettingsSection(
    state: ProviderManagerUiState,
    onProviderSelected: (ProviderType) -> Unit,
    onLabelChanged: (String) -> Unit,
    onSecretChanged: (String) -> Unit,
    onPaidToggled: (Boolean) -> Unit,
    onAddKey: () -> Unit,
    onTestKey: (String) -> Unit,
    onToggleEnabled: (String, Boolean) -> Unit,
    onDeleteKey: (String) -> Unit,
    onSelectJobModel: (JobRole, String) -> Unit,
) {
    val cardBorder = BorderStroke(1.dp, NexTeraColors.BorderSubtle)
    val cardShape = RoundedCornerShape(14.dp)

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        // 1. Key Manager Card
        Surface(
            modifier = Modifier.fillMaxWidth(),
            color = NexTeraColors.SurfaceCard,
            shape = cardShape,
            border = cardBorder,
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    "Multi-provider Key Manager",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = NexTeraColors.TextPrimary,
                )
                Text(
                    "Keys are encrypted with Android Keystore AES-256-GCM. Only the last 4 characters are shown. Gemini limits are shared per project — extra keys from one project do not add quota.",
                    style = MaterialTheme.typography.bodySmall,
                    color = NexTeraColors.TextSecondary,
                )

                state.statusNotice?.let { notice ->
                    Text(
                        text = notice,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (state.isErrorNotice) NexTeraColors.IndicatorRed else NexTeraColors.IndicatorGreen,
                    )
                }

                // Existing keys list
                for (entry in state.keys) {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        color = Color(0xFF101010),
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, NexTeraColors.BorderSubtle),
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(8.dp)
                                        .clip(CircleShape)
                                        .background(
                                            if (entry.isEnabled) NexTeraColors.IndicatorGreen else NexTeraColors.IndicatorRed,
                                        ),
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        "${entry.label} (${entry.provider.displayName})",
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Medium,
                                        color = NexTeraColors.TextPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        "${entry.maskedDisplay()} • ${if (entry.isPaid) "Paid" else "Free"} • ${if (entry.isEnabled) "Enabled" else "Disabled"}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = NexTeraColors.TextSecondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                OutlinedButton(
                                    onClick = { onTestKey(entry.id) },
                                    enabled = state.testingKeyId != entry.id,
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Text(if (state.testingKeyId == entry.id) "Testing…" else "Test", style = MaterialTheme.typography.labelSmall)
                                }
                                OutlinedButton(
                                    onClick = { onToggleEnabled(entry.id, !entry.isEnabled) },
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Text(if (entry.isEnabled) "Disable" else "Enable", style = MaterialTheme.typography.labelSmall)
                                }
                                TextButton(onClick = { onDeleteKey(entry.id) }) {
                                    Text("Delete", color = NexTeraColors.IndicatorRed, style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                    }
                }

                // Add new key form
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    for (provider in ProviderType.entries) {
                        val selected = state.newKeyProvider == provider
                        OutlinedButton(
                            onClick = { onProviderSelected(provider) },
                            border = BorderStroke(
                                1.dp,
                                if (selected) Color.White else NexTeraColors.BorderSubtle,
                            ),
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(provider.displayName, color = if (selected) Color.White else NexTeraColors.TextSecondary)
                        }
                    }
                }
                OutlinedTextField(
                    value = state.newKeyLabel,
                    onValueChange = onLabelChanged,
                    label = { Text("Label (e.g., Personal OpenAI)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = state.newKeySecret,
                    onValueChange = onSecretChanged,
                    label = { Text("${state.newKeyProvider.displayName} API key") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(
                        checked = state.newKeyIsPaid,
                        onCheckedChange = onPaidToggled,
                    )
                    Text(
                        "Paid provider / key (ask before switching automatically)",
                        style = MaterialTheme.typography.bodySmall,
                        color = NexTeraColors.TextSecondary,
                    )
                }
                Button(
                    onClick = onAddKey,
                    enabled = state.newKeySecret.trim().length >= 4,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Add encrypted key")
                }
            }
        }

        // 2. Per-job Model Picker Card
        Surface(
            modifier = Modifier.fillMaxWidth(),
            color = NexTeraColors.SurfaceCard,
            shape = cardShape,
            border = cardBorder,
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    "Model per job (cheaper defaults)",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = NexTeraColors.TextPrimary,
                )
                JobModelPickerRow(
                    job = JobRole.VOICE,
                    selectedModel = state.jobConfig.voiceModel,
                    options = JobModelConfig.GEMINI_VOICE_MODELS,
                    onSelect = { onSelectJobModel(JobRole.VOICE, it) },
                )
                val allTextModels = listOf(JobModelConfig.AUTO_MODEL_ID) + JobModelConfig.GEMINI_TEXT_MODELS + JobModelConfig.OPENAI_TEXT_MODELS
                for (job in listOf(JobRole.PLANNER, JobRole.CHAT, JobRole.RESEARCH)) {
                    JobModelPickerRow(
                        job = job,
                        selectedModel = state.jobConfig.modelFor(job),
                        options = allTextModels,
                        onSelect = { onSelectJobModel(job, it) },
                    )
                }
            }
        }
    }
}

@Composable
private fun JobModelPickerRow(
    job: JobRole,
    selectedModel: String,
    options: List<String>,
    onSelect: (String) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            "${job.label}: $selectedModel",
            style = MaterialTheme.typography.labelMedium,
            color = NexTeraColors.TextPrimary,
        )
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            options.chunked(3).forEach { rowOptions ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    for (model in rowOptions) {
                        val active = model == selectedModel
                        val shortLabel = when (model) {
                            JobModelConfig.AUTO_MODEL_ID -> "Auto"
                            "gemini-3.5-flash-lite" -> "3.5 Lite"
                            "gemini-3.8-flash" -> "3.8 Flash"
                            "gemini-3.8-live" -> "3.8 Live"
                            "gpt-4o-mini" -> "4o-mini"
                            "gpt-4o" -> "GPT-4o"
                            else -> model
                        }
                        OutlinedButton(
                            onClick = { onSelect(model) },
                            border = BorderStroke(1.dp, if (active) Color.White else NexTeraColors.BorderSubtle),
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(
                                shortLabel,
                                maxLines = 1,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (active) Color.White else NexTeraColors.TextSecondary,
                            )
                        }
                    }
                    repeat(3 - rowOptions.size) {
                        Box(modifier = Modifier.weight(1f))
                    }
                }
            }
        }
    }
}
