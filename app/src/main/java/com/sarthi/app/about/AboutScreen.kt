package com.sarthi.app.about

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.sarthi.app.ui.NexTeraColors
import com.sarthi.app.ui.NexTeraLogo

/**
 * Read-only About screen backed strictly by compile-time constants (`AppInfoConstants`)
 * and runtime signing certificate SHA-256 fingerprint (`CertFingerprintHelper`).
 * Does NOT claim the APK is tamper-proof and does NOT inject developer info into AI prompts.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AboutScreen(
    onOpenUrl: (String) -> Unit,
    onCopyText: (String) -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val fingerprint = remember(context) { CertFingerprintHelper.getCurrentSha256Fingerprint(context) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .statusBarsPadding()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "About",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                color = Color.White,
            )
            TextButton(
                onClick = onBack,
                modifier = Modifier.heightIn(min = 48.dp),
            ) { Text("Back") }
        }

        // App Header
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            color = NexTeraColors.SurfaceCard,
            border = BorderStroke(1.dp, NexTeraColors.BorderSubtle),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(18.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                NexTeraLogo(size = 52.dp, animated = false)
                Text(
                    text = AppInfoConstants.APP_NAME,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                )
                Text(
                    text = "Version ${AppInfoConstants.versionLabel}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = NexTeraColors.TextSecondary,
                )
                Text(
                    text = "Requires ${AppInfoConstants.MIN_ANDROID_LABEL}",
                    style = MaterialTheme.typography.labelSmall,
                    color = NexTeraColors.TextMuted,
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = { onOpenUrl(AppInfoConstants.GITHUB_REPO_URL) },
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp),
                    ) { Text("Repo") }
                    OutlinedButton(
                        onClick = { onOpenUrl(AppInfoConstants.GITHUB_ISSUES_URL) },
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp),
                    ) { Text("Issues") }
                }
            }
        }

        // Developer Details (read-only constants from code)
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
                Text(
                    text = AppInfoConstants.DEVELOPER_TITLE,
                    style = MaterialTheme.typography.titleSmall,
                    color = Color.White,
                )
                Text(
                    text = AppInfoConstants.DEVELOPER_NAME,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White,
                )
                Text(
                    text = AppInfoConstants.DEVELOPER_ROLE,
                    style = MaterialTheme.typography.bodySmall,
                    color = NexTeraColors.TextPrimary,
                )
                Text(
                    text = "${AppInfoConstants.DEVELOPER_LOCATION} • ${AppInfoConstants.CONTACT_EMAIL}",
                    style = MaterialTheme.typography.bodySmall,
                    color = NexTeraColors.TextSecondary,
                )
                Text(
                    text = AppInfoConstants.DEVELOPER_SUMMARY,
                    style = MaterialTheme.typography.bodySmall,
                    color = NexTeraColors.TextSecondary,
                )

                InfoBlock(label = "Education", value = AppInfoConstants.DEVELOPER_EDUCATION)
                InfoBlock(label = "Experience", value = AppInfoConstants.DEVELOPER_EXPERIENCE)
                InfoBlock(label = "Skills", value = AppInfoConstants.DEVELOPER_SKILLS)

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "Projects",
                        style = MaterialTheme.typography.labelLarge,
                        color = Color.White,
                    )
                    for (project in AppInfoConstants.DEVELOPER_PROJECTS) {
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onOpenUrl(project.url) },
                            shape = RoundedCornerShape(12.dp),
                            color = Color(0xFF141416),
                            border = BorderStroke(1.dp, NexTeraColors.BorderSubtle),
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    text = "${project.name} ↗",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium,
                                    color = Color.White,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = project.description,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = NexTeraColors.TextSecondary,
                                )
                            }
                        }
                    }
                }

                FlowRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val linkPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp)
                    OutlinedButton(
                        onClick = { onOpenUrl(AppInfoConstants.DEVELOPER_GITHUB_URL) },
                        contentPadding = linkPadding,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) { Text("GitHub", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis) }
                    OutlinedButton(
                        onClick = { onOpenUrl(AppInfoConstants.DEVELOPER_LINKEDIN_URL) },
                        contentPadding = linkPadding,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) { Text("LinkedIn", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis) }
                    OutlinedButton(
                        onClick = { onOpenUrl(AppInfoConstants.DEVELOPER_LEETCODE_URL) },
                        contentPadding = linkPadding,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) { Text("LeetCode", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis) }
                }
            }
        }

        // Signing Certificate Fingerprint (check skipped cleanly in debug builds)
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
                Text("Signing certificate (SHA-256)", style = MaterialTheme.typography.titleSmall, color = Color.White)
                if (com.sarthi.app.BuildConfig.DEBUG) {
                    Text(
                        text = "Debug build — certificate check skipped for development.",
                        style = MaterialTheme.typography.bodySmall,
                        color = NexTeraColors.TextSecondary,
                    )
                }
                Text(
                    text = fingerprint,
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    color = NexTeraColors.TextPrimary,
                )
                Text(
                    text = "Compare this fingerprint with the official release note to check which certificate signed this APK. This does not make the app tamper-proof.",
                    style = MaterialTheme.typography.labelSmall,
                    color = NexTeraColors.TextMuted,
                )
                OutlinedButton(
                    onClick = { onCopyText(fingerprint) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                ) { Text("Copy fingerprint") }
            }
        }
    }
}

@Composable
private fun InfoBlock(label: String, value: String) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            color = Color.White,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            color = NexTeraColors.TextSecondary,
        )
    }
}
