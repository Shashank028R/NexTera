package com.sarthi.app.onboarding

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.sarthi.app.about.AppInfoConstants
import com.sarthi.app.ui.NexTeraColors
import com.sarthi.app.ui.StatusDot

/**
 * Interactive Setup Guide for API keys (Gemini required; OpenAI & Cloudflare optional),
 * official links, costs/tiers, key test button, and Android 14+ restricted settings steps.
 */
@Composable
fun SetupGuideScreen(
    hasGeminiKey: Boolean,
    isTestingGemini: Boolean,
    geminiTestMessage: String?,
    isAccessibilityEnabled: Boolean,
    isNotificationAccessEnabled: Boolean,
    notificationsGranted: Boolean,
    callingPermissionsGranted: Boolean,
    onOpenUrl: (String) -> Unit,
    onTestGeminiKey: () -> Unit,
    onOpenSettingsKeys: () -> Unit,
    onOpenAppInfo: () -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
    onOpenNotificationAccessSettings: () -> Unit,
    onRequestNotifications: () -> Unit,
    onRequestCallingPermissions: () -> Unit,
    onDone: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Setup Guide",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                )
                Text(
                    text = "Requires ${AppInfoConstants.MIN_ANDROID_LABEL}",
                    style = MaterialTheme.typography.labelSmall,
                    color = NexTeraColors.TextMuted,
                )
            }
            TextButton(
                onClick = onDone,
                modifier = Modifier.heightIn(min = 48.dp),
            ) { Text("Done") }
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // 1. Gemini (Required)
            GuideCard(
                title = "1. Gemini API key (Required)",
                statusActive = hasGeminiKey,
                statusText = if (hasGeminiKey) "Saved" else "Required",
                body = "1) Open Google AI Studio and create an API key.\n" +
                    "2) Free tier has strict rate limits, and Google may use unpaid prompts/audio to improve products (EEA/UK/CH excluded). Paid billing removes training use.\n" +
                    "3) Paste your key in Settings → AI & keys (encrypted locally with Android Keystore).",
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { onOpenUrl("https://aistudio.google.com/apikey") },
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp),
                    ) { Text("Get key") }
                    OutlinedButton(
                        onClick = { onOpenUrl("https://ai.google.dev/gemini-api/docs/pricing") },
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp),
                    ) { Text("Pricing") }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = onOpenSettingsKeys,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp),
                    ) { Text("Enter key") }
                    OutlinedButton(
                        onClick = onTestGeminiKey,
                        enabled = !isTestingGemini && hasGeminiKey,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp),
                    ) {
                        if (isTestingGemini) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        } else {
                            Text("Test key")
                        }
                    }
                }
                geminiTestMessage?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = NexTeraColors.TextSecondary)
                }
            }

            // 2. OpenAI (Optional)
            GuideCard(
                title = "2. OpenAI API key (Optional)",
                statusActive = true,
                statusText = "Optional",
                body = "Pay-as-you-go prepaid credits (no API free tier). API inputs/outputs are not used to train models by default (up to 30-day abuse retention). " +
                    "Add it inside Settings → AI & keys → Advanced AI & providers, where you can test it anytime.",
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { onOpenUrl("https://platform.openai.com/api-keys") },
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp),
                    ) { Text("API keys") }
                    OutlinedButton(
                        onClick = { onOpenUrl("https://openai.com/api/pricing/") },
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp),
                    ) { Text("Pricing") }
                }
            }

            // 3. Cloudflare Workers AI (Optional — Images)
            GuideCard(
                title = "3. Cloudflare Workers AI (Optional — Images)",
                statusActive = true,
                statusText = "Optional",
                body = "Free plan includes 10,000 Neurons/day (resets 00:00 UTC; paid $0.011/1,000 Neurons). Zero retention after inference; no model training.\n" +
                    "In Cloudflare Dashboard: copy your Account ID → My Profile → API Tokens → Create Token (Account → Workers AI → Read/Edit). Add & test inside Settings → Advanced AI & providers.",
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { onOpenUrl("https://dash.cloudflare.com") },
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp),
                    ) { Text("Dashboard") }
                    OutlinedButton(
                        onClick = { onOpenUrl("https://developers.cloudflare.com/workers-ai/platform/pricing/") },
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp),
                    ) { Text("Pricing") }
                }
            }

            // 4. Restricted Settings walkthrough (Android 14/15 sideloaded APK)
            GuideCard(
                title = "4. Permissions & \"Allow restricted settings\"",
                statusActive = isAccessibilityEnabled && notificationsGranted,
                statusText = if (isAccessibilityEnabled && notificationsGranted) "Ready" else "Action needed",
                body = "On Android 14/15, sideloaded APKs show \"Restricted setting\" when enabling Accessibility or Notification Access:\n" +
                    "1) Tap Accessibility below and try toggling NexTera once to trigger the prompt, then tap OK.\n" +
                    "2) Tap Open App Info → tap ⋮ (top-right) → \"Allow restricted settings\" → confirm PIN/biometric.\n" +
                    "3) Return to Accessibility / Notification Access and toggle NexTera ON.",
            ) {
                Button(
                    onClick = onOpenAppInfo,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                ) { Text("Open App Info (Allow restricted settings)") }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = onOpenAccessibilitySettings,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp),
                    ) { Text(if (isAccessibilityEnabled) "Access ✓" else "Accessibility") }
                    OutlinedButton(
                        onClick = onOpenNotificationAccessSettings,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp),
                    ) { Text(if (isNotificationAccessEnabled) "Notifs ✓" else "Notif Access") }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = onRequestNotifications,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp),
                    ) { Text(if (notificationsGranted) "Alerts ✓" else "Notifications") }
                    OutlinedButton(
                        onClick = onRequestCallingPermissions,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp),
                    ) { Text(if (callingPermissionsGranted) "Calling ✓" else "Calling") }
                }
            }
        }

        Button(
            onClick = onDone,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 50.dp),
        ) { Text("Finish setup guide") }
    }
}

@Composable
private fun GuideCard(
    title: String,
    statusActive: Boolean,
    statusText: String,
    body: String,
    actions: @Composable () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = NexTeraColors.SurfaceCard,
        border = BorderStroke(1.dp, NexTeraColors.BorderSubtle),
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
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White,
                    modifier = Modifier.weight(1f),
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    StatusDot(active = statusActive, size = 6.dp)
                    Text(statusText, style = MaterialTheme.typography.labelSmall, color = NexTeraColors.TextSecondary)
                }
            }
            Text(
                text = body,
                style = MaterialTheme.typography.bodySmall,
                color = NexTeraColors.TextSecondary,
            )
            actions()
        }
    }
}
