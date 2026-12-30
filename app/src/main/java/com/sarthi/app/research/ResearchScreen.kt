package com.sarthi.app.research

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import com.sarthi.app.ui.NexTeraColors
import com.sarthi.app.ui.NexTeraFrostedTopBar

@OptIn(ExperimentalLayoutApi::class)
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
    val snackbarHostState = remember { SnackbarHostState() }
    var pendingExportReport by remember { mutableStateOf<ResearchReport?>(null) }
    var showExportMenu by remember { mutableStateOf(false) }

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

    LaunchedEffect(uiState.notice) {
        val note = uiState.notice
        if (!note.isNullOrBlank()) {
            snackbarHostState.showSnackbar(note)
        }
    }

    Scaffold(
        containerColor = Color.Transparent,
        topBar = {
            NexTeraFrostedTopBar(
                title = if (uiState.selectedReport != null) "Report" else "Research",
                onBack = {
                    if (uiState.selectedReport != null) onSelectReport(null) else onBack()
                },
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
                        color = Color.White,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "${activeReport.status} • ${activeReport.requestsUsed}/${activeReport.requestBudget} reqs • Read-only",
                        style = MaterialTheme.typography.labelMedium,
                        color = NexTeraColors.TextSecondary,
                    )
                    Spacer(Modifier.height(10.dp))
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Button(
                            onClick = {
                                pendingExportReport = activeReport
                                val safeName = activeReport.topic.take(24).replace(Regex("""[^\w]+"""), "_")
                                pdfLauncher.launch("nextera_research_$safeName.pdf")
                            },
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) { Text("Save PDF", maxLines = 1, softWrap = false) }
                        OutlinedButton(
                            onClick = {
                                pendingExportReport = activeReport
                                val safeName = activeReport.topic.take(24).replace(Regex("""[^\w]+"""), "_")
                                mdLauncher.launch("nextera_research_$safeName.md")
                            },
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) { Text("Save MD", maxLines = 1, softWrap = false) }
                        Box {
                            OutlinedButton(
                                onClick = { showExportMenu = true },
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) { Text("More", maxLines = 1, softWrap = false) }
                            DropdownMenu(
                                expanded = showExportMenu,
                                onDismissRequest = { showExportMenu = false },
                                modifier = Modifier.background(Color(0xF5141414)),
                            ) {
                                DropdownMenuItem(
                                    text = { Text("Delete report", color = NexTeraColors.IndicatorRed) },
                                    onClick = {
                                        showExportMenu = false
                                        onDeleteReport(activeReport.id)
                                        onSelectReport(null)
                                    },
                                )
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
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("Summary", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = Color.White)
                            Text(activeReport.synthesis, style = MaterialTheme.typography.bodyMedium, color = Color.White)
                        }
                    }
                }
                items(activeReport.findings) { finding ->
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = NexTeraColors.SurfaceCard,
                        border = BorderStroke(1.dp, NexTeraColors.BorderSubtle),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(finding.question, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = Color.White)
                            Text(finding.summary, style = MaterialTheme.typography.bodyMedium, color = NexTeraColors.TextSecondary)
                            if (finding.sources.isNotEmpty()) {
                                FlowRow(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    finding.sources.forEach { src ->
                                        OutlinedButton(
                                            onClick = { onOpenUrl(src.uri) },
                                            modifier = Modifier.heightIn(min = 48.dp),
                                        ) {
                                            Text(
                                                "↗ ${src.title}",
                                                style = MaterialTheme.typography.labelSmall,
                                                maxLines = 1,
                                                softWrap = false,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                    }
                                }
                            }
                            if (finding.fallbackBrowserOnly) {
                                OutlinedButton(
                                    onClick = { onOpenChromeSearch(finding.question) },
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) {
                                    Text("Open Chrome", maxLines = 1, softWrap = false)
                                }
                            }
                        }
                    }
                }
                if (activeReport.disagreements.isNotBlank()) {
                    item {
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = NexTeraColors.SurfaceCard,
                            border = BorderStroke(1.dp, NexTeraColors.BorderSubtle),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text("Disagreements", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = Color.White)
                                Text(activeReport.disagreements, style = MaterialTheme.typography.bodyMedium, color = NexTeraColors.TextSecondary)
                            }
                        }
                    }
                }
                if (activeReport.unknowns.isNotBlank()) {
                    item {
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = NexTeraColors.SurfaceCard,
                            border = BorderStroke(1.dp, NexTeraColors.BorderSubtle),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text("Unknowns & Gaps", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = Color.White)
                                Text(activeReport.unknowns, style = MaterialTheme.typography.bodyMedium, color = NexTeraColors.TextSecondary)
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
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = NexTeraColors.SurfaceCard,
                        border = BorderStroke(1.dp, NexTeraColors.BorderSubtle),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text("Deep web research", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = Color.White)
                            OutlinedTextField(
                                value = uiState.topicInput,
                                onValueChange = onTopicChanged,
                                label = { Text("Topic") },
                                placeholder = { Text("e.g., Best laptops for CSE students") },
                                enabled = !uiState.isRunning,
                                maxLines = 3,
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Text(
                                "Questions: ${uiState.questionCount} • Budget: ${uiState.budgetRequests} reqs (today: $dailyRequestCount)",
                                style = MaterialTheme.typography.labelMedium,
                                color = NexTeraColors.TextSecondary,
                            )
                            FlowRow(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                for (n in listOf(2, 3, 4, 5)) {
                                    OutlinedButton(
                                        onClick = { onQuestionCountChanged(n) },
                                        enabled = !uiState.isRunning,
                                        border = BorderStroke(1.dp, if (uiState.questionCount == n) Color.White else NexTeraColors.BorderSubtle),
                                        modifier = Modifier.heightIn(min = 48.dp),
                                    ) {
                                        Text("$n", maxLines = 1, softWrap = false, color = if (uiState.questionCount == n) Color.White else NexTeraColors.TextSecondary)
                                    }
                                }
                            }
                            Text(
                                text = ResearchBudget.QUOTA_DISCLOSURE,
                                style = MaterialTheme.typography.bodySmall,
                                color = NexTeraColors.TextSecondary,
                            )
                            if (uiState.isRunning) {
                                LinearProgressIndicator(
                                    progress = {
                                        (uiState.usedRequests.toFloat() / uiState.budgetRequests.coerceAtLeast(1)).coerceIn(0f, 1f)
                                    },
                                    color = Color.White,
                                    trackColor = Color(0xFF2A2A2A),
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                Text(uiState.progressText, style = MaterialTheme.typography.bodySmall, color = NexTeraColors.TextSecondary)
                            }
                            FlowRow(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Button(
                                    onClick = onStartResearch,
                                    enabled = uiState.topicInput.isNotBlank() && !uiState.isRunning,
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) {
                                    if (uiState.isRunning) {
                                        CircularProgressIndicator(strokeWidth = 2.dp, color = Color.Black, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(8.dp))
                                        Text("Researching…", maxLines = 1, softWrap = false)
                                    } else {
                                        Text("Research", maxLines = 1, softWrap = false)
                                    }
                                }
                                if (uiState.isRunning) {
                                    OutlinedButton(
                                        onClick = onCancelResearch,
                                        modifier = Modifier.heightIn(min = 48.dp),
                                    ) { Text("Cancel", maxLines = 1, softWrap = false) }
                                }
                            }
                        }
                    }
                }
                if (uiState.reports.isNotEmpty()) {
                    item {
                        Text("Saved reports", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = Color.White)
                    }
                    items(uiState.reports, key = { it.id }) { report ->
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = NexTeraColors.SurfaceCard,
                            border = BorderStroke(1.dp, NexTeraColors.BorderSubtle),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onSelectReport(report) },
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        report.topic,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        color = Color.White,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        "${report.status} • ${report.citations.size} sources",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = NexTeraColors.TextSecondary,
                                    )
                                }
                                TextButton(
                                    onClick = { onDeleteReport(report.id) },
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
}
