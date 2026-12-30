package com.sarthi.app.ui

import android.app.StatusBarManager
import android.content.ComponentName
import android.graphics.drawable.Icon
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.sarthi.app.R
import com.sarthi.app.gemini.CloudflareImageSettingsCard
import com.sarthi.app.gemini.QuotaDashboardState
import com.sarthi.app.providers.JobRole
import com.sarthi.app.providers.ProviderManagerUiState
import com.sarthi.app.providers.ProviderSettingsSection
import com.sarthi.app.providers.ProviderType
import com.sarthi.app.voice.DefaultAssistantHelper
import com.sarthi.app.voice.NexTeraTileService

/**
 * Organized Settings tab:
 * - Missing permissions surfaced at the very top
 * - Sections: AI & keys, Voice, Permissions, Safety, Data
 * - Advanced options tucked cleanly inside collapsible rows
 */
@Composable
fun SettingsScreen(
    uiState: MainUiState,
    dailyRequestCount: Int,
    dailyRequestBudget: Int = 500,
    quotaDashboard: QuotaDashboardState = QuotaDashboardState(),
    isAccessibilityEnabled: Boolean = false,
    notificationsGranted: Boolean = false,
    isNotificationAccessEnabled: Boolean = false,
    callingPermissionsGranted: Boolean = false,
    hasFileAccess: Boolean = false,
    tempFileCount: Int = 0,
    tempBytes: Long = 0L,
    contentPadding: PaddingValues = PaddingValues(),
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
    onSaveDailyBudget: (Int) -> Unit = {},
    onOpenAiStudioLimits: () -> Unit = {},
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
    onOpenAccessibilitySettings: () -> Unit = {},
    onRequestNotifications: () -> Unit = {},
    onOpenNotificationAccessSettings: () -> Unit = {},
    onRequestCallingPermissions: () -> Unit = {},
    onOpenFiles: () -> Unit = {},
    onClearTempFiles: () -> Unit = {},
    onOpenHistory: () -> Unit = {},
    onClearHistory: () -> Unit = {},
    onOpenProfile: () -> Unit = {},
    onOpenCustomInstructions: () -> Unit = {},
    onOpenSetupGuide: () -> Unit = {},
    onOpenPrivacy: () -> Unit = {},
    onOpenAbout: () -> Unit = {},
    autoStartVoiceOnOpen: Boolean = true,
    onToggleAutoStartVoiceOnOpen: (Boolean) -> Unit = {},
    historyRecallEnabled: Boolean = true,
    onToggleHistoryRecall: (Boolean) -> Unit = {},
    onClearAllHistory: () -> Unit = {},
    onBack: () -> Unit = {},
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var showKeyText by remember { mutableStateOf(false) }
    var showForgetDialog by remember { mutableStateOf(false) }
    var showClearHistoryDialog by remember { mutableStateOf(false) }
    var budgetDraft by remember(dailyRequestBudget) { mutableStateOf(dailyRequestBudget.toString()) }
    var tileStatus by remember { mutableStateOf<String?>(null) }

    // Collapsible advanced sections (collapsed by default for clarity)
    var advancedAiExpanded by remember { mutableStateOf(false) }
    var advancedVoiceExpanded by remember { mutableStateOf(false) }
    var knowledgeExpanded by remember { mutableStateOf(false) }

    var assistantStatus by remember {
        mutableStateOf(DefaultAssistantHelper.getStatus(context))
    }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                assistantStatus = DefaultAssistantHelper.getStatus(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    if (showForgetDialog) {
        AlertDialog(
            onDismissRequest = { showForgetDialog = false },
            containerColor = Color(0xFF0C0C0F),
            title = { Text("Forget API key?") },
            text = { Text("This deletes your encrypted Gemini API key from this device.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        showForgetDialog = false
                        onClearKey()
                    },
                ) { Text("Forget key", color = NexTeraColors.IndicatorRed) }
            },
            dismissButton = {
                TextButton(onClick = { showForgetDialog = false }) { Text("Cancel") }
            },
        )
    }

    if (showClearHistoryDialog) {
        AlertDialog(
            onDismissRequest = { showClearHistoryDialog = false },
            containerColor = Color(0xFF0C0C0F),
            title = { Text("Delete all history?") },
            text = { Text("This permanently deletes chats, voice transcripts, and task history from this device.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        showClearHistoryDialog = false
                        onClearAllHistory()
                        onClearHistory()
                    },
                ) { Text("Delete", color = NexTeraColors.IndicatorRed) }
            },
            dismissButton = {
                TextButton(onClick = { showClearHistoryDialog = false }) { Text("Cancel") }
            },
        )
    }

    val missingAnyPermission = !isAccessibilityEnabled || !notificationsGranted ||
        !isNotificationAccessEnabled || !callingPermissionsGranted

    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(contentPadding)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = "Settings",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
            color = Color.White,
        )

        // 0. Missing permissions alert at the very top
        if (missingAnyPermission) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                color = Color(0xFF1A1010),
                border = BorderStroke(1.dp, NexTeraColors.IndicatorRed.copy(alpha = 0.7f)),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        StatusDot(active = false)
                        Text(
                            "Permissions needed",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = Color.White,
                        )
                    }
                    if (!isAccessibilityEnabled) {
                        Button(
                            onClick = onOpenAccessibilitySettings,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp),
                        ) { Text("Enable Accessibility Service") }
                    }
                    if (!notificationsGranted) {
                        OutlinedButton(
                            onClick = onRequestNotifications,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp),
                        ) { Text("Enable Notifications (STOP & Reminders)") }
                    }
                    if (!isNotificationAccessEnabled) {
                        OutlinedButton(
                            onClick = onOpenNotificationAccessSettings,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp),
                        ) { Text("Enable Notification Access") }
                    }
                    if (!callingPermissionsGranted) {
                        OutlinedButton(
                            onClick = onRequestCallingPermissions,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp),
                        ) { Text("Enable Calling (Contacts & Phone)") }
                    }
                }
            }
        }

        // 1. AI & KEYS
        SectionHeaderText("AI & keys")
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            color = NexTeraColors.SurfaceCard,
            border = BorderStroke(1.dp, NexTeraColors.BorderSubtle),
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    StatusDot(active = uiState.hasSavedKey)
                    Text(
                        text = if (uiState.hasSavedKey) {
                            "Gemini key saved (Keystore AES-256-GCM)"
                        } else {
                            "No Gemini API key saved"
                        },
                        style = MaterialTheme.typography.titleSmall,
                        color = Color.White,
                    )
                }

                OutlinedTextField(
                    value = uiState.apiKeyInput,
                    onValueChange = onApiKeyChanged,
                    label = {
                        Text(if (uiState.hasSavedKey) "Replace Gemini API key" else "Gemini API key")
                    },
                    placeholder = { Text("Paste key from Google AI Studio") },
                    singleLine = true,
                    visualTransformation = if (showKeyText) {
                        VisualTransformation.None
                    } else {
                        PasswordVisualTransformation()
                    },
                    trailingIcon = {
                        TextButton(
                            onClick = { showKeyText = !showKeyText },
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) { Text(if (showKeyText) "Hide" else "Show") }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Button(
                        onClick = onSaveKey,
                        enabled = !uiState.isTesting && uiState.apiKeyInput.isNotBlank(),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp),
                    ) { Text("Save key") }
                    OutlinedButton(
                        onClick = onTestKey,
                        enabled = !uiState.isTesting,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp),
                    ) {
                        if (uiState.isTesting) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        } else {
                            Text("Test key")
                        }
                    }
                }

                if (uiState.hasSavedKey) {
                    TextButton(
                        onClick = { showForgetDialog = true },
                        enabled = !uiState.isTesting,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) { Text("Forget key", color = NexTeraColors.IndicatorRed) }
                }

                uiState.statusBanner?.let { banner ->
                    val (borderCol, msg) = when (banner) {
                        is KeyStatusBanner.Success -> NexTeraColors.IndicatorGreen to banner.message
                        is KeyStatusBanner.Error -> NexTeraColors.IndicatorRed to banner.message
                        is KeyStatusBanner.Info -> NexTeraColors.BorderStrong to banner.message
                    }
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        color = Color(0xFF141416),
                        border = BorderStroke(1.dp, borderCol),
                    ) {
                        Text(msg, style = MaterialTheme.typography.bodySmall, color = Color.White, modifier = Modifier.padding(12.dp))
                    }
                }
            }
        }

        // Daily quota & API health card (honest local tracking + AI Studio link)
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            color = NexTeraColors.SurfaceCard,
            border = BorderStroke(1.dp, NexTeraColors.BorderSubtle),
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Daily usage & health", style = MaterialTheme.typography.titleSmall, color = Color.White)
                    TextButton(
                        onClick = onOpenAiStudioLimits,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) { Text("AI Studio →", color = NexTeraColors.TextSecondary) }
                }
                val ratio = if (dailyRequestBudget > 0) {
                    (dailyRequestCount.toFloat() / dailyRequestBudget.toFloat()).coerceIn(0f, 1f)
                } else {
                    0f
                }
                Text(
                    "$dailyRequestCount / $dailyRequestBudget requests today",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color.White,
                )
                LinearProgressIndicator(
                    progress = { ratio },
                    color = if (ratio >= 0.85f) NexTeraColors.IndicatorRed else Color.White,
                    trackColor = Color(0xFF262626),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(4.dp)),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("History recall (AI search)", style = MaterialTheme.typography.titleSmall, color = Color.White)
                        Text(
                            "Lets Voice search past chats, voice transcripts & tasks locally (passwords/OTPs filtered).",
                            style = MaterialTheme.typography.bodySmall,
                            color = NexTeraColors.TextSecondary,
                        )
                    }
                    androidx.compose.material3.Switch(
                        checked = historyRecallEnabled,
                        onCheckedChange = onToggleHistoryRecall,
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    QuotaMiniCol("Text", quotaDashboard.text.usedToday, quotaDashboard.text.statusLabel, quotaDashboard.text.isHealthy, Modifier.weight(1f))
                    QuotaMiniCol("Actions", quotaDashboard.action.usedToday, quotaDashboard.action.statusLabel, quotaDashboard.action.isHealthy, Modifier.weight(1f))
                    QuotaMiniCol("Images", quotaDashboard.image.usedToday, quotaDashboard.image.statusLabel, quotaDashboard.image.isHealthy, Modifier.weight(1f))
                    QuotaMiniCol("Audio", quotaDashboard.audio.usedToday, quotaDashboard.audio.statusLabel, quotaDashboard.audio.isHealthy, Modifier.weight(1f))
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedTextField(
                        value = budgetDraft,
                        onValueChange = { budgetDraft = it.filter(Char::isDigit).take(6) },
                        label = { Text("Daily budget") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedButton(
                        onClick = {
                            val parsed = budgetDraft.toIntOrNull()
                            if (parsed != null && parsed > 0) onSaveDailyBudget(parsed)
                        },
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) { Text("Save") }
                }
            }
        }

        // Collapsible Advanced AI & Providers
        ToolRowCard(
            iconRes = R.drawable.ic_line_chat,
            title = "Custom instructions",
            subtitle = "Add, edit, disable or delete your personal prompt preferences",
            onClick = onOpenCustomInstructions,
        )

        CollapsibleSection(
            title = "Advanced AI & providers",
            subtitle = "Multi-provider keys, Cloudflare images, planner models & thinking",
            expanded = advancedAiExpanded,
            onToggle = { advancedAiExpanded = !advancedAiExpanded },
        ) {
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

            CloudflareImageSettingsCard()

            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = Color(0xFF101012),
                border = BorderStroke(1.dp, NexTeraColors.BorderSubtle),
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text("Planner models & thinking", style = MaterialTheme.typography.titleSmall, color = Color.White)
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
                    Text(
                        "Thinking level: ${uiState.thinkingLevel}",
                        style = MaterialTheme.typography.labelMedium,
                        color = NexTeraColors.TextSecondary,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        for (level in listOf("low", "medium", "high")) {
                            OutlinedButton(
                                onClick = { onThinkingLevelChanged(level) },
                                border = BorderStroke(
                                    1.dp,
                                    if (uiState.thinkingLevel == level) Color.White else NexTeraColors.BorderSubtle,
                                ),
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp),
                            ) { Text(level, maxLines = 1, style = MaterialTheme.typography.labelSmall) }
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        OutlinedButton(
                            onClick = { onPlannerModelChanged("auto") },
                            border = BorderStroke(
                                1.dp,
                                if (uiState.plannerModel == "auto") Color.White else NexTeraColors.BorderSubtle,
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp),
                        ) { Text("Auto", maxLines = 1) }
                        OutlinedButton(
                            onClick = { onPlannerModelChanged("gemini-3.8-flash") },
                            border = BorderStroke(
                                1.dp,
                                if (uiState.plannerModel == "gemini-3.8-flash") Color.White else NexTeraColors.BorderSubtle,
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp),
                        ) { Text("3.8 Flash", maxLines = 1) }
                        OutlinedButton(
                            onClick = { onPlannerModelChanged("gemini-3.5-flash-lite") },
                            border = BorderStroke(
                                1.dp,
                                if (uiState.plannerModel == "gemini-3.5-flash-lite") Color.White else NexTeraColors.BorderSubtle,
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp),
                        ) { Text("3.5 Lite", maxLines = 1) }
                    }
                    Button(
                        onClick = onSaveModels,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp),
                    ) { Text("Save model settings") }
                }
            }
        }

        // 2. VOICE
        SectionHeaderText("Voice")
        Surface(
            modifier = Modifier.fillMaxWidth(),
            color = NexTeraColors.SurfaceCard,
            shape = RoundedCornerShape(16.dp),
            border = BorderStroke(1.dp, NexTeraColors.BorderSubtle),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        "Auto-start voice on open",
                        style = MaterialTheme.typography.titleSmall,
                        color = Color.White,
                    )
                    Text(
                        text = if (autoStartVoiceOnOpen) {
                            "Live Voice activates automatically when you open NexTera (unlocked, key saved, mic allowed)."
                        } else {
                            "Manual mode: tap Start Voice on Home to activate Live Voice."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = NexTeraColors.TextSecondary,
                    )
                }
                androidx.compose.material3.Switch(
                    checked = autoStartVoiceOnOpen,
                    onCheckedChange = onToggleAutoStartVoiceOnOpen,
                )
            }
        }
        Surface(
            modifier = Modifier.fillMaxWidth(),
            color = NexTeraColors.SurfaceCard,
            shape = RoundedCornerShape(16.dp),
            border = BorderStroke(
                1.dp,
                if (assistantStatus.isDefaultAssistant) NexTeraColors.IndicatorGreen else NexTeraColors.BorderSubtle,
            ),
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    StatusDot(active = assistantStatus.isDefaultAssistant)
                    Text("Default digital assistant", style = MaterialTheme.typography.titleSmall, color = Color.White)
                }
                Text(
                    text = if (assistantStatus.isDefaultAssistant) {
                        "Set as default assistant."
                    } else {
                        "Not set (current: ${DefaultAssistantHelper.currentHolderLabel(context, assistantStatus.currentHolderPackage)}). No wake word; mic stays off until invoked."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = NexTeraColors.TextSecondary,
                )
                Button(
                    onClick = {
                        if (!DefaultAssistantHelper.openDefaultAssistantSettings(context)) {
                            Toast.makeText(context, "Could not open assistant settings.", Toast.LENGTH_SHORT).show()
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                ) {
                    Text(if (assistantStatus.isDefaultAssistant) "Manage default assistant" else "Set as default assistant")
                }
            }
        }

        Surface(
            modifier = Modifier.fillMaxWidth(),
            color = NexTeraColors.SurfaceCard,
            shape = RoundedCornerShape(16.dp),
            border = BorderStroke(1.dp, NexTeraColors.BorderSubtle),
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("Quick Settings tile", style = MaterialTheme.typography.titleSmall, color = Color.White)
                Text(
                    "Start or stop Live Voice in one tap from your notification shade.",
                    style = MaterialTheme.typography.bodySmall,
                    color = NexTeraColors.TextSecondary,
                )
                OutlinedButton(
                    onClick = {
                        val sbm = context.getSystemService(StatusBarManager::class.java)
                        if (sbm == null) {
                            tileStatus = "StatusBarManager unavailable."
                            return@OutlinedButton
                        }
                        sbm.requestAddTileService(
                            ComponentName(context, NexTeraTileService::class.java),
                            "NexTera Voice",
                            Icon.createWithResource(context, R.drawable.ic_nextera_tile),
                            ContextCompat.getMainExecutor(context),
                        ) { result ->
                            val msg = when (result) {
                                StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED -> "Quick Settings tile added."
                                StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED -> "Tile is already in Quick Settings."
                                StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_NOT_ADDED -> "Tile not added."
                                else -> "Could not add tile (code $result)."
                            }
                            tileStatus = msg
                            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                ) { Text("Add Quick Settings tile") }
                tileStatus?.let {
                    Text(it, style = MaterialTheme.typography.labelSmall, color = NexTeraColors.TextSecondary)
                }
            }
        }

        CollapsibleSection(
            title = "Advanced voice",
            subtitle = "${uiState.liveVoiceName} • ${uiState.liveModel}",
            expanded = advancedVoiceExpanded,
            onToggle = { advancedVoiceExpanded = !advancedVoiceExpanded },
        ) {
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
                label = { Text("Live voice name") },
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
                        border = BorderStroke(
                            1.dp,
                            if (uiState.liveVoiceName == preset) Color.White else NexTeraColors.BorderSubtle,
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp),
                    ) { Text(preset, maxLines = 1, style = MaterialTheme.typography.labelSmall) }
                }
            }
            Button(
                onClick = onSaveModels,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
            ) { Text("Save voice settings") }
        }

        // 3. PERMISSIONS
        SectionHeaderText("Permissions")
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            color = NexTeraColors.SurfaceCard,
            border = BorderStroke(1.dp, NexTeraColors.BorderSubtle),
        ) {
            Column(modifier = Modifier.padding(vertical = 4.dp)) {
                PermissionRow("Accessibility Service", isAccessibilityEnabled, onOpenAccessibilitySettings)
                PermissionRow("Notifications (STOP & Reminders)", notificationsGranted, onRequestNotifications)
                PermissionRow("Notification Access", isNotificationAccessEnabled, onOpenNotificationAccessSettings)
                PermissionRow("Calling (Contacts & Phone)", callingPermissionsGranted, onRequestCallingPermissions)
                PermissionRow("File access (optional)", hasFileAccess, onOpenFiles)
                PermissionRow(
                    "Default digital assistant",
                    assistantStatus.isDefaultAssistant,
                    { DefaultAssistantHelper.openDefaultAssistantSettings(context) },
                )
            }
        }

        // 4. SAFETY
        SectionHeaderText("Safety")
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            color = NexTeraColors.SurfaceCard,
            border = BorderStroke(1.dp, NexTeraColors.BorderSubtle),
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    NexTeraLineIcon(iconRes = R.drawable.ic_line_shield, tint = Color.White, size = 20.dp)
                    Text("Built-in protections (always active)", style = MaterialTheme.typography.titleSmall, color = Color.White)
                }
                Text(
                    "• Banking, UPI, payment, and password apps are blocked.\n" +
                        "• Destructive actions and file reads always require a manual Allow tap.\n" +
                        "• Calls/messages ask once before executing.\n" +
                        "• STOP immediately cancels voice and running tasks.\n" +
                        "• No wake word and no background screen reading.",
                    style = MaterialTheme.typography.bodySmall,
                    color = NexTeraColors.TextSecondary,
                )
            }
        }

        // 5. DATA
        SectionHeaderText("Data")
        val aliasStore = remember(context) { com.sarthi.app.refine.ChatAliasStore.create(context) }
        var aliases by remember { mutableStateOf(aliasStore.loadAll()) }
        var aliasesExpanded by remember { mutableStateOf(false) }
        CollapsibleSection(
            title = "Saved chat aliases",
            subtitle = "${aliases.size} remembered chat shortcut(s) (tap to manage or delete)",
            expanded = aliasesExpanded,
            onToggle = {
                aliasesExpanded = !aliasesExpanded
                if (aliasesExpanded) aliases = aliasStore.loadAll()
            },
        ) {
            if (aliases.isEmpty()) {
                Text(
                    "No saved chat aliases yet. NexTera only remembers a choice after you agree.",
                    style = MaterialTheme.typography.bodySmall,
                    color = NexTeraColors.TextSecondary,
                )
            } else {
                for (a in aliases) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                "\"${a.spokenName}\" → ${a.chatDisplayName}",
                                style = MaterialTheme.typography.bodyMedium,
                                color = Color.White,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                "${a.appLabel}${if (a.username.isNotBlank()) " • @${a.username}" else ""}",
                                style = MaterialTheme.typography.labelSmall,
                                color = NexTeraColors.TextSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        TextButton(
                            onClick = {
                                aliasStore.delete(a.id)
                                aliases = aliasStore.loadAll()
                            },
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) { Text("Delete", color = NexTeraColors.IndicatorRed) }
                    }
                }
                OutlinedButton(
                    onClick = {
                        aliasStore.clearAll()
                        aliases = emptyList()
                    },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                ) { Text("Clear all saved aliases") }
            }
        }
        val formAnswerStore = remember(context) { com.sarthi.app.formfill.FormAnswerStore.create(context) }
        var formAnswers by remember { mutableStateOf(formAnswerStore.loadAll()) }
        var formAnswersExpanded by remember { mutableStateOf(false) }
        CollapsibleSection(
            title = "Saved form answers",
            subtitle = "${formAnswers.size} opt-in answer(s) (no passwords or gov IDs ever stored)",
            expanded = formAnswersExpanded,
            onToggle = {
                formAnswersExpanded = !formAnswersExpanded
                if (formAnswersExpanded) formAnswers = formAnswerStore.loadAll()
            },
        ) {
            if (formAnswers.isEmpty()) {
                Text(
                    "No saved form answers yet. NexTera only saves non-sensitive answers when you agree.",
                    style = MaterialTheme.typography.bodySmall,
                    color = NexTeraColors.TextSecondary,
                )
            } else {
                for ((key, value) in formAnswers.entries.sortedBy { it.key }) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                key.replace('_', ' '),
                                style = MaterialTheme.typography.bodyMedium,
                                color = Color.White,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                value,
                                style = MaterialTheme.typography.labelSmall,
                                color = NexTeraColors.TextSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        TextButton(
                            onClick = {
                                formAnswerStore.delete(key)
                                formAnswers = formAnswerStore.loadAll()
                            },
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) { Text("Delete", color = NexTeraColors.IndicatorRed) }
                    }
                }
                OutlinedButton(
                    onClick = {
                        formAnswerStore.clearAll()
                        formAnswers = emptyMap()
                    },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                ) { Text("Clear all saved answers") }
            }
        }
        CollapsibleSection(
            title = "Local knowledge base",
            subtitle = "${uiState.knowledgeEntries.size} saved entries (on-device only)",
            expanded = knowledgeExpanded,
            onToggle = { knowledgeExpanded = !knowledgeExpanded },
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                TextButton(
                    onClick = onResetKnowledge,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text("Reset defaults") }
            }
            OutlinedTextField(
                value = uiState.knowledgeKeyInput,
                onValueChange = onKnowledgeKeyChanged,
                label = { Text("Topic / label") },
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
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
            ) { Text("Save entry") }
            for (entry in uiState.knowledgeEntries) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(entry.key, style = MaterialTheme.typography.labelMedium, color = Color.White)
                        Text(entry.value, style = MaterialTheme.typography.bodySmall, color = NexTeraColors.TextSecondary)
                    }
                    TextButton(
                        onClick = { onDeleteKnowledge(entry.id) },
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) { Text("Delete", color = NexTeraColors.IndicatorRed) }
                }
            }
        }

        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            color = NexTeraColors.SurfaceCard,
            border = BorderStroke(1.dp, NexTeraColors.BorderSubtle),
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Temp extracted files", style = MaterialTheme.typography.titleSmall, color = Color.White)
                        Text(
                            "$tempFileCount file(s) • $tempBytes B (auto-cleared)",
                            style = MaterialTheme.typography.bodySmall,
                            color = NexTeraColors.TextSecondary,
                        )
                    }
                    TextButton(
                        onClick = onClearTempFiles,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) { Text("Clear", color = NexTeraColors.IndicatorRed) }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("History recall (AI search)", style = MaterialTheme.typography.titleSmall, color = Color.White)
                        Text(
                            "Lets Voice search past chats, voice transcripts & tasks locally (passwords/OTPs filtered).",
                            style = MaterialTheme.typography.bodySmall,
                            color = NexTeraColors.TextSecondary,
                        )
                    }
                    androidx.compose.material3.Switch(
                        checked = historyRecallEnabled,
                        onCheckedChange = onToggleHistoryRecall,
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = onOpenHistory,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp),
                    ) { Text("View history") }
                    OutlinedButton(
                        onClick = { showClearHistoryDialog = true },
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp),
                    ) { Text("Clear history", color = NexTeraColors.IndicatorRed) }
                }
            }
        }
        // 6. Account, Guide & About links
        SectionHeaderText("Info & guide")
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            ToolRowCard(
                iconRes = R.drawable.ic_line_settings,
                title = "Local Profile",
                subtitle = "Optional encrypted notes — never sent to AI or backed up",
                onClick = onOpenProfile,
            )
            ToolRowCard(
                iconRes = R.drawable.ic_line_play,
                title = "Setup guide",
                subtitle = "API keys, costs, test button, and Android 14+ restricted settings",
                onClick = onOpenSetupGuide,
            )
            ToolRowCard(
                iconRes = R.drawable.ic_line_shield,
                title = "Privacy policy",
                subtitle = "Data sent to AI providers, free-tier terms, and permissions",
                onClick = onOpenPrivacy,
            )
            ToolRowCard(
                iconRes = R.drawable.ic_line_tools,
                title = "About NexTera",
                subtitle = "Version, developer info, GitHub, and signing certificate SHA-256",
                onClick = onOpenAbout,
            )
        }
        Spacer(modifier = Modifier.height(6.dp))
    }
}

@Composable
private fun QuotaMiniCol(
    label: String,
    used: Int,
    status: String,
    healthy: Boolean,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = NexTeraColors.TextMuted)
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            StatusDot(active = healthy, size = 6.dp)
            Text(
                "$used • $status",
                style = MaterialTheme.typography.labelSmall,
                color = NexTeraColors.TextPrimary,
            )
        }
    }
}

@Composable
private fun PermissionRow(
    title: String,
    granted: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        StatusDot(active = granted)
        Text(
            text = title,
            style = MaterialTheme.typography.bodyMedium,
            color = Color.White,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = if (granted) "On" else "Fix",
            style = MaterialTheme.typography.labelMedium,
            color = if (granted) NexTeraColors.TextSecondary else NexTeraColors.IndicatorRed,
        )
    }
}
