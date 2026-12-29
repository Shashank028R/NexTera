package com.sarthi.app.research

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ResearchScreen(
    uiState: ResearchUiState,
    dailyRequestCount: Int,
    onTopicChanged: (String) -> Unit,
    onQuestionCountChanged: (Int) -> Unit,
    onStartResearch: () -> Unit,
    onCancelResearch: () -> Unit,
    onSelectReport: (ResearchReport?) -> Unit,
    onDeleteReport: (String) -> Unit,
    onExportMarkdown: (ResearchReport, Uri) -> Unit,
    onExportPdf: (ResearchReport, Uri) -> Unit,
    onOpenUrl: (String) -> Unit,
    onOpenChromeSearch: (String) -> Unit,
    onBack: () -> Unit,
) {
    var pendingExportReport by remember { mutableStateOf<ResearchReport?>(null) }

    val mdLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/markdown"),
    ) { uri ->
        val r = pendingExportReport
        if (uri != null && r != null) onExportMarkdown(r, uri)
    }
    val pdfLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/pdf"),
    ) { uri ->
        val r = pendingExportReport
        if (uri != null && r != null) onExportPdf(r, uri)
    }

    Scaffold(
        containerColor = Color.Transparent,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color(0xBB000000),
                    scrolledContainerColor = Color(0xEE000000),
                ),
                title = { Text(if (uiState.selectedReport != null) "Report" else "Research") },
                navigationIcon = {
                    TextButton(
                        onClick = {
                            if (uiState.selectedReport != null) onSelectReport(null) else onBack()
                        },
                    ) { Text("Back") }
                },
            )
        },
    ) { innerPadding ->
        val activeReport = uiState.selectedReport
        if (activeReport != null) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .imePadding()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item {
                    Text(
                        activeReport.topic,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        "Status: ${activeReport.status} • Requests: ${activeReport.requestsUsed}/${activeReport.requestBudget} • Read-only",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = {
                                pendingExportReport = activeReport
                                val safeName = activeReport.topic.take(24).replace(Regex("""[^\w]+"""), "_")
                                mdLauncher.launch("nextera_research_$safeName.md")
                            },
                            modifier = Modifier.weight(1f),
                        ) { Text("Export .md") }
                        OutlinedButton(
                            onClick = {
                                pendingExportReport = activeReport
                                val safeName = activeReport.topic.take(24).replace(Regex("""[^\w]+"""), "_")
                                pdfLauncher.launch("nextera_research_$safeName.pdf")
                            },
                            modifier = Modifier.weight(1f),
                        ) { Text("Export .pdf") }
                    }
                }
                item {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("Summary", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                            Text(activeReport.synthesis, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
                items(activeReport.findings) { finding ->
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                    ) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(finding.question, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                            Text(finding.summary, style = MaterialTheme.typography.bodyMedium)
                            if (finding.sources.isNotEmpty()) {
                                Row(
                                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    finding.sources.forEach { src ->
                                        OutlinedButton(onClick = { onOpenUrl(src.uri) }) {
                                            Text("↗ ${src.title}", style = MaterialTheme.typography.labelSmall)
                                        }
                                    }
                                }
                            }
                            if (finding.fallbackBrowserOnly) {
                                OutlinedButton(onClick = { onOpenChromeSearch(finding.question) }) {
                                    Text("Open in Chrome ↗")
                                }
                            }
                        }
                    }
                }
                if (activeReport.disagreements.isNotBlank()) {
                    item {
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer),
                        ) {
                            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text("Disagreements", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                                Text(activeReport.disagreements, style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                    }
                }
                if (activeReport.unknowns.isNotBlank()) {
                    item {
                        Card(modifier = Modifier.fillMaxWidth()) {
                            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text("Unknowns & Gaps", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                                Text(activeReport.unknowns, style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                    }
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .imePadding()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text("Read-only deep research", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                            OutlinedTextField(
                                value = uiState.topicInput,
                                onValueChange = onTopicChanged,
                                label = { Text("Research topic") },
                                placeholder = { Text("e.g., Best laptops for CSE students in India") },
                                enabled = !uiState.isRunning,
                                maxLines = 2,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Text(
                                "Sub-questions: ${uiState.questionCount} • Max budget: ${uiState.budgetRequests} API requests (today: $dailyRequestCount)",
                                style = MaterialTheme.typography.labelMedium,
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                for (n in listOf(2, 3, 4, 5)) {
                                    OutlinedButton(
                                        onClick = { onQuestionCountChanged(n) },
                                        enabled = !uiState.isRunning,
                                        modifier = Modifier.weight(1f),
                                    ) {
                                        Text(if (uiState.questionCount == n) "✓ $n" else "$n")
                                    }
                                }
                            }
                            Text(
                                text = ResearchBudget.QUOTA_DISCLOSURE,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                text = "Safety: Research is strictly read-only. Web content can never trigger phone actions, messages, or purchases.",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                            if (uiState.isRunning) {
                                LinearProgressIndicator(
                                    progress = {
                                        (uiState.usedRequests.toFloat() / uiState.budgetRequests.coerceAtLeast(1))
                                            .coerceIn(0f, 1f)
                                    },
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                Text(uiState.progressText, style = MaterialTheme.typography.bodySmall)
                                Button(onClick = onCancelResearch, modifier = Modifier.fillMaxWidth()) {
                                    Text("Cancel research")
                                }
                            } else {
                                Button(
                                    onClick = onStartResearch,
                                    enabled = uiState.topicInput.isNotBlank(),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text("Start research (≤ ${uiState.budgetRequests} requests)")
                                }
                            }
                            uiState.notice?.let { note ->
                                Text(note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary)
                            }
                        }
                    }
                }
                if (uiState.reports.isNotEmpty()) {
                    item {
                        Text("Saved reports", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    }
                    items(uiState.reports, key = { it.id }) { report ->
                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onSelectReport(report) },
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(14.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        report.topic,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        "${report.status} • ${report.citations.size} citations • ${report.requestsUsed}/${report.requestBudget} reqs",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                TextButton(onClick = { onDeleteReport(report.id) }) {
                                    Text("Delete", color = MaterialTheme.colorScheme.error)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
