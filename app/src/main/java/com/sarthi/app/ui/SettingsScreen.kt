package com.sarthi.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp

import com.sarthi.app.providers.JobRole
import com.sarthi.app.providers.ProviderManagerUiState
import com.sarthi.app.providers.ProviderSettingsSection
import com.sarthi.app.providers.ProviderType

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    uiState: MainUiState,
    dailyRequestCount: Int,
    providerState: ProviderManagerUiState = ProviderManagerUiState(),
    onProviderSelected: (ProviderType) -> Unit = {},
    onProviderLabelChanged: (String) -> Unit = {},
    onProviderSecretChanged: (String) -> Unit = {},
    onProviderPaidToggled: (Boolean) -> Unit = {},
    onProviderAddKey: () -> Unit = {},
    onProviderTestKey: (String) -> Unit = {},
    onProviderToggleEnabled: (String, Boolean) -> Unit = { _, _ -> },
    onProviderDeleteKey: (String) -> Unit = {},
    onProviderSelectJobModel: (JobRole, String) -> Unit = { _, _ -> },
    onApiKeyChanged: (String) -> Unit,
    onSaveKey: () -> Unit,
    onTestKey: () -> Unit,
    onClearKey: () -> Unit,
    onPlannerModelChanged: (String) -> Unit,
    onFallbackModelChanged: (String) -> Unit,
    onLiveModelChanged: (String) -> Unit,
    onLiveVoiceNameChanged: (String) -> Unit,
    onThinkingLevelChanged: (String) -> Unit,
    onSaveModels: () -> Unit,
    onKnowledgeKeyChanged: (String) -> Unit,
    onKnowledgeValueChanged: (String) -> Unit,
    onAddKnowledge: () -> Unit,
    onDeleteKnowledge: (String) -> Unit,
    onResetKnowledge: () -> Unit,
    onBack: () -> Unit,
) {
    var showKeyText by remember { mutableStateOf(false) }
    var showForgetDialog by remember { mutableStateOf(false) }

    if (showForgetDialog) {
        AlertDialog(
            onDismissRequest = { showForgetDialog = false },
            title = { Text("Forget API key?") },
            text = { Text("This deletes your encrypted Gemini API key from this device.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        showForgetDialog = false
                        onClearKey()
                    },
                ) {
                    Text("Forget key")
                }
            },
            dismissButton = {
                TextButton(onClick = { showForgetDialog = false }) {
                    Text("Cancel")
                }
            },
        )
    }

    Scaffold(
        containerColor = Color.Transparent,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color(0xBB000000),
                    scrolledContainerColor = Color(0xEE000000),
                ),
                title = { Text("Settings") },
                navigationIcon = {
                    TextButton(onClick = onBack) {
                        Text("Back")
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
                .padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = if (uiState.hasSavedKey) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceVariant
                    },
                ),
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        text = "Stored key status",
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = if (uiState.hasSavedKey) {
                            "Key saved (encrypted with Android Keystore AES-256-GCM)"
                        } else {
                            "No API key saved"
                        },
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }

            OutlinedTextField(
                value = uiState.apiKeyInput,
                onValueChange = onApiKeyChanged,
                label = {
                    Text(
                        if (uiState.hasSavedKey) {
                            "New Gemini API key (optional)"
                        } else {
                            "Gemini API key"
                        },
                    )
                },
                placeholder = { Text("Paste key from Google AI Studio") },
                singleLine = true,
                visualTransformation = if (showKeyText) {
                    VisualTransformation.None
                } else {
                    PasswordVisualTransformation()
                },
                trailingIcon = {
                    TextButton(onClick = { showKeyText = !showKeyText }) {
                        Text(if (showKeyText) "Hide" else "Show")
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Button(
                    onClick = onSaveKey,
                    enabled = !uiState.isTesting && uiState.apiKeyInput.isNotBlank(),
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Save key")
                }
                OutlinedButton(
                    onClick = onTestKey,
                    enabled = !uiState.isTesting,
                    modifier = Modifier.weight(1f),
                ) {
                    if (uiState.isTesting) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                        )
                    } else {
                        Text("Test key")
                    }
                }
            }

            if (uiState.hasSavedKey) {
                TextButton(
                    onClick = { showForgetDialog = true },
                    enabled = !uiState.isTesting,
                ) {
                    Text("Forget key")
                }
            }

            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Text("Daily usage", style = MaterialTheme.typography.titleSmall)
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "Today's Gemini requests: $dailyRequestCount",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }

            uiState.statusBanner?.let { banner ->
                val (containerColor, contentColor, title) = when (banner) {
                    is KeyStatusBanner.Success -> Triple(
                        MaterialTheme.colorScheme.secondaryContainer,
                        MaterialTheme.colorScheme.onSecondaryContainer,
                        "Success",
                    )

                    is KeyStatusBanner.Error -> Triple(
                        MaterialTheme.colorScheme.errorContainer,
                        MaterialTheme.colorScheme.onErrorContainer,
                        "Error",
                    )

                    is KeyStatusBanner.Info -> Triple(
                        MaterialTheme.colorScheme.surfaceVariant,
                        MaterialTheme.colorScheme.onSurfaceVariant,
                        "Status",
                    )
                }

                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(
                        containerColor = containerColor,
                        contentColor = contentColor,
                    ),
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(
                            text = title,
                            style = MaterialTheme.typography.titleSmall,
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = when (banner) {
                                is KeyStatusBanner.Success -> banner.message
                                is KeyStatusBanner.Error -> banner.message
                                is KeyStatusBanner.Info -> banner.message
                            },
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
            }

            Text(
                text = "Your key stays on this device encrypted with an Android Keystore AES key " +
                    "and is sent only in the x-goog-api-key header to generativelanguage.googleapis.com. " +
                    "\"Test key\" calls GET /v1beta/models?pageSize=1 (zero generation tokens). " +
                    "If the field is blank, \"Test key\" tests your saved encrypted key.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Spacer(modifier = Modifier.height(8.dp))

            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text("Planner models", style = MaterialTheme.typography.titleSmall)
                    OutlinedTextField(
                        value = uiState.plannerModel,
                        onValueChange = onPlannerModelChanged,
                        label = { Text("Primary planner model") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = uiState.fallbackModel,
                        onValueChange = onFallbackModelChanged,
                        label = { Text("Fallback model (429 / timeout)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = uiState.liveModel,
                        onValueChange = onLiveModelChanged,
                        label = { Text("Live voice model (WebSocket)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = uiState.liveVoiceName,
                        onValueChange = onLiveVoiceNameChanged,
                        label = { Text("Live voice name (API studio voice)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        for (preset in listOf("Charon", "Orus", "Algenib", "Kore")) {
                            OutlinedButton(
                                onClick = { onLiveVoiceNameChanged(preset) },
                                modifier = Modifier.weight(1f),
                            ) {
                                Text(preset, maxLines = 1, style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                    Text(
                        "Thinking level (higher = smarter logic, slightly slower): ${uiState.thinkingLevel}",
                        style = MaterialTheme.typography.labelMedium,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        for (level in listOf("low", "medium", "high")) {
                            OutlinedButton(
                                onClick = { onThinkingLevelChanged(level) },
                                modifier = Modifier.weight(1f),
                            ) {
                                Text(
                                    if (uiState.thinkingLevel == level) "✓ $level" else level,
                                    maxLines = 1,
                                    style = MaterialTheme.typography.labelSmall,
                                )
                            }
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedButton(
                            onClick = { onPlannerModelChanged("gemini-3.8-flash") },
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("3.8 Flash")
                        }
                        OutlinedButton(
                            onClick = { onPlannerModelChanged("gemini-3.5-flash-lite") },
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("3.5 Lite")
                        }
                    }
                    Button(
                        onClick = onSaveModels,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Save model settings")
                    }
                }
            }

            ProviderSettingsSection(
                state = providerState,
                onProviderSelected = onProviderSelected,
                onLabelChanged = onProviderLabelChanged,
                onSecretChanged = onProviderSecretChanged,
                onPaidToggled = onProviderPaidToggled,
                onAddKey = onProviderAddKey,
                onTestKey = onProviderTestKey,
                onToggleEnabled = onProviderToggleEnabled,
                onDeleteKey = onProviderDeleteKey,
                onSelectJobModel = onProviderSelectJobModel,
            )

            com.sarthi.app.gemini.CloudflareImageSettingsCard()

            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text("Local knowledge base", style = MaterialTheme.typography.titleSmall)
                        TextButton(onClick = onResetKnowledge) {
                            Text("Reset defaults")
                        }
                    }
                    Text(
                        text = "Stored only on this device. Used by NexTera Voice and tasks to answer questions about you and its developer.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        value = uiState.knowledgeKeyInput,
                        onValueChange = onKnowledgeKeyChanged,
                        label = { Text("Topic / label (e.g., Email, College)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = uiState.knowledgeValueInput,
                        onValueChange = onKnowledgeValueChanged,
                        label = { Text("Detail") },
                        maxLines = 3,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Button(
                        onClick = onAddKnowledge,
                        enabled = uiState.knowledgeKeyInput.isNotBlank() && uiState.knowledgeValueInput.isNotBlank(),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Save to knowledge base")
                    }
                    for (entry in uiState.knowledgeEntries) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(entry.key, style = MaterialTheme.typography.labelMedium)
                                Text(
                                    entry.value,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            TextButton(onClick = { onDeleteKnowledge(entry.id) }) {
                                Text("Delete")
                            }
                        }
                    }
                }
            }
        }
    }
}
