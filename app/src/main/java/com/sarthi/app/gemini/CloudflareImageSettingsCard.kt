package com.sarthi.app.gemini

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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.sarthi.app.providers.KeyValidationResult
import com.sarthi.app.ui.NexTeraColors
import kotlinx.coroutines.launch

/**
 * Monochrome Cloudflare Workers AI image-generation settings card.
 * Stores Account ID + API Token encrypted via Android Keystore AES-256-GCM.
 */
@Composable
fun CloudflareImageSettingsCard() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val store = remember(context) { CloudflareImageStore.create(context) }

    var cfg by remember { mutableStateOf(store.loadConfig()) }
    var accountIdInput by remember { mutableStateOf("") }
    var tokenInput by remember { mutableStateOf("") }
    var status by remember { mutableStateOf<String?>(null) }
    var isError by remember { mutableStateOf(false) }
    var isTesting by remember { mutableStateOf(false) }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = NexTeraColors.SurfaceCard,
        shape = RoundedCornerShape(14.dp),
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
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(
                            if (cfg.isConfigured) NexTeraColors.IndicatorGreen else NexTeraColors.IndicatorRed,
                        ),
                )
                Text(
                    "Image Generation (Cloudflare Workers AI)",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = NexTeraColors.TextPrimary,
                )
            }
            Text(
                text = if (cfg.isConfigured) {
                    "Configured • Account ${cfg.maskedAccountId} • Token ${cfg.maskedToken} (encrypted)"
                } else {
                    "Add your Cloudflare Account ID & Workers AI API Token to generate images on the free tier (10,000 neurons/day)."
                },
                style = MaterialTheme.typography.bodySmall,
                color = NexTeraColors.TextSecondary,
            )

            // Provider choice: Cloudflare vs Gemini Nano Banana
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                for (choice in ImageProviderChoice.entries) {
                    val selected = cfg.preferredProvider == choice
                    OutlinedButton(
                        onClick = {
                            store.savePreferredProvider(choice)
                            cfg = store.loadConfig()
                            status = "Image provider set to ${choice.label}."
                            isError = false
                        },
                        border = BorderStroke(1.dp, if (selected) Color.White else NexTeraColors.BorderSubtle),
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(
                            choice.label,
                            color = if (selected) Color.White else NexTeraColors.TextSecondary,
                            style = MaterialTheme.typography.labelSmall,
                        )
                    }
                }
            }

            // Cloudflare model picker
            Text(
                "Cloudflare model: ${cfg.model.substringAfterLast('/')}",
                style = MaterialTheme.typography.labelMedium,
                color = NexTeraColors.TextPrimary,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                for (m in CloudflareImageClient.AVAILABLE_MODELS) {
                    val active = cfg.model == m
                    val short = when {
                        m.contains("flux") -> "FLUX.1"
                        m.contains("lightning") -> "SDXL Lite"
                        else -> "SDXL Base"
                    }
                    OutlinedButton(
                        onClick = {
                            store.saveModel(m)
                            cfg = store.loadConfig()
                            status = "Model set to $short."
                            isError = false
                        },
                        border = BorderStroke(1.dp, if (active) Color.White else NexTeraColors.BorderSubtle),
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(
                            short,
                            maxLines = 1,
                            color = if (active) Color.White else NexTeraColors.TextSecondary,
                            style = MaterialTheme.typography.labelSmall,
                        )
                    }
                }
            }

            OutlinedTextField(
                value = accountIdInput,
                onValueChange = { accountIdInput = it },
                label = { Text(if (cfg.isConfigured) "New Cloudflare Account ID" else "Cloudflare Account ID") },
                placeholder = { Text("32-character Account ID from Cloudflare Dashboard") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = tokenInput,
                onValueChange = { tokenInput = it },
                label = { Text(if (cfg.isConfigured) "New Cloudflare API Token" else "Cloudflare API Token") },
                placeholder = { Text("Token with Workers AI Read/Edit permission") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth(),
            )

            status?.let { msg ->
                Text(
                    msg,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (isError) NexTeraColors.IndicatorRed else NexTeraColors.IndicatorGreen,
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = {
                        runCatching {
                            store.saveCredentials(accountIdInput, tokenInput)
                            cfg = store.loadConfig()
                            accountIdInput = ""
                            tokenInput = ""
                            status = "Saved Cloudflare credentials (${cfg.maskedToken})."
                            isError = false
                        }.onFailure { err ->
                            status = err.message ?: "Failed to save credentials."
                            isError = true
                        }
                    },
                    enabled = accountIdInput.isNotBlank() && tokenInput.isNotBlank(),
                    modifier = Modifier.weight(1f),
                ) { Text("Save") }

                OutlinedButton(
                    onClick = {
                        val acc = accountIdInput.trim().ifEmpty { cfg.accountId }
                        val tok = tokenInput.trim().ifEmpty { cfg.apiToken }
                        isTesting = true
                        status = "Testing Cloudflare…"
                        isError = false
                        scope.launch {
                            val res = CloudflareImageClient().testCredentials(acc, tok)
                            isTesting = false
                            when (res) {
                                is KeyValidationResult.Valid -> {
                                    status = res.message
                                    isError = false
                                }
                                is KeyValidationResult.Invalid -> {
                                    status = res.message
                                    isError = true
                                }
                            }
                        }
                    },
                    enabled = !isTesting && (cfg.isConfigured || (accountIdInput.isNotBlank() && tokenInput.isNotBlank())),
                    modifier = Modifier.weight(1f),
                ) { Text(if (isTesting) "Testing…" else "Test") }
            }

            if (cfg.isConfigured) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    TextButton(
                        onClick = {
                            store.clearCredentials()
                            cfg = store.loadConfig()
                            status = "Cloudflare credentials deleted."
                            isError = false
                        },
                    ) {
                        Text("Delete Cloudflare key", color = NexTeraColors.IndicatorRed)
                    }
                }
            }
        }
    }
}
