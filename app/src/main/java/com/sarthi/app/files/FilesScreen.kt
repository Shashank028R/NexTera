package com.sarthi.app.files

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.sarthi.app.ui.NexTeraColors
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FilesScreen(
    uiState: FilesUiState,
    onRefreshAccess: () -> Unit,
    onIndexAllFiles: () -> Unit,
    onFolderPicked: (Uri) -> Unit,
    onSearchChanged: (String) -> Unit,
    onTypeFilterChanged: (FileTypeFilter) -> Unit,
    onDateFilterChanged: (DateFilter) -> Unit,
    onQuestionChanged: (String) -> Unit,
    onRequestReadFile: (FileIndexEntry) -> Unit,
    onAllowRead: () -> Unit,
    onDenyRead: () -> Unit,
    onClearTempNow: () -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val dateFmt = SimpleDateFormat("dd MMM", Locale.getDefault())
    val folderPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree(),
    ) { uri ->
        if (uri != null) onFolderPicked(uri)
    }

    LaunchedEffect(Unit) {
        onRefreshAccess()
    }

    // Per-file, per-task tap-Allow consent dialog before reading ANY bytes.
    uiState.pendingConsent?.let { req ->
        AlertDialog(
            onDismissRequest = onDenyRead,
            containerColor = Color(0xFF0A0A0A),
            title = { Text("Allow reading this file?", color = Color.White) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        "File: ${req.file.displayName}",
                        color = Color.White,
                        fontWeight = FontWeight.Medium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text("Size: ${req.file.formattedSize()}", color = NexTeraColors.TextSecondary)
                    Text("Will send relevant excerpts to: ${req.targetProviderName}", color = NexTeraColors.TextSecondary)
                    Text(
                        "Only relevant parts are extracted locally. Original file is never modified or deleted. File text is treated strictly as data, never instructions.",
                        style = MaterialTheme.typography.bodySmall,
                        color = NexTeraColors.TextMuted,
                    )
                }
            },
            confirmButton = {
                Button(onClick = onAllowRead) { Text("Allow") }
            },
            dismissButton = {
                TextButton(onClick = onDenyRead) { Text("Deny", color = NexTeraColors.IndicatorRed) }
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
                title = { Text("Files") },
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
            // 1. Access & Folder Picker Card
            item {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    color = NexTeraColors.SurfaceCard,
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, NexTeraColors.BorderSubtle),
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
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
                                        if (uiState.hasAllFilesAccess || uiState.selectedFolderLabel != null) {
                                            NexTeraColors.IndicatorGreen
                                        } else {
                                            NexTeraColors.IndicatorRed
                                        },
                                    ),
                            )
                            Text(
                                text = when {
                                    uiState.hasAllFilesAccess -> "All files access enabled (${uiState.indexedCount} indexed)"
                                    uiState.selectedFolderLabel != null -> "Folder: ${uiState.selectedFolderLabel} (${uiState.indexedCount} indexed)"
                                    else -> "File access not set up"
                                },
                                style = MaterialTheme.typography.titleSmall,
                                color = Color.White,
                            )
                        }
                        Text(
                            text = "Optional sideload All files access lets NexTera search file names, types, and dates locally (zero contents read). Or use the safer Folder picker alternative below. No root required.",
                            style = MaterialTheme.typography.bodySmall,
                            color = NexTeraColors.TextSecondary,
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            OutlinedButton(
                                onClick = {
                                    runCatching {
                                        val intent = Intent(
                                            Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                                            Uri.parse("package:${context.packageName}"),
                                        )
                                        context.startActivity(intent)
                                    }.onFailure {
                                        context.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
                                    }
                                },
                                modifier = Modifier.weight(1f),
                            ) { Text(if (uiState.hasAllFilesAccess) "Manage access" else "All files access", style = MaterialTheme.typography.labelSmall) }
                            Button(
                                onClick = { folderPicker.launch(null) },
                                modifier = Modifier.weight(1f),
                            ) { Text("Pick folder", style = MaterialTheme.typography.labelSmall) }
                        }
                        if (uiState.hasAllFilesAccess) {
                            OutlinedButton(onClick = onIndexAllFiles, modifier = Modifier.fillMaxWidth()) {
                                Text("Refresh local metadata index")
                            }
                        }
                    }
                }
            }

            // 2. Temp Storage Cleanup Bar
            item {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    color = NexTeraColors.SurfaceCard,
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, NexTeraColors.BorderSubtle),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Temp extracted storage", style = MaterialTheme.typography.labelMedium, color = Color.White)
                            Text(
                                "${uiState.tempFileCount} file(s) • ${uiState.tempBytes} B (auto-cleared after task & on start)",
                                style = MaterialTheme.typography.labelSmall,
                                color = NexTeraColors.TextSecondary,
                            )
                        }
                        TextButton(onClick = onClearTempNow) {
                            Text("Clear now", color = NexTeraColors.IndicatorRed)
                        }
                    }
                }
            }

            uiState.statusNotice?.let { note ->
                item {
                    Text(
                        text = note,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (uiState.isError) NexTeraColors.IndicatorRed else NexTeraColors.IndicatorGreen,
                    )
                }
            }

            // 3. Search & Filters (metadata-only!)
            item {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    color = NexTeraColors.SurfaceCard,
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, NexTeraColors.BorderSubtle),
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedTextField(
                            value = uiState.searchQuery,
                            onValueChange = onSearchChanged,
                            label = { Text("Search file name (metadata only)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            for (tf in FileTypeFilter.entries) {
                                val selected = uiState.typeFilter == tf
                                OutlinedButton(
                                    onClick = { onTypeFilterChanged(tf) },
                                    border = BorderStroke(1.dp, if (selected) Color.White else NexTeraColors.BorderSubtle),
                                ) {
                                    Text(tf.label, color = if (selected) Color.White else NexTeraColors.TextSecondary, style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            for (df in DateFilter.entries) {
                                val selected = uiState.dateFilter == df
                                OutlinedButton(
                                    onClick = { onDateFilterChanged(df) },
                                    border = BorderStroke(1.dp, if (selected) Color.White else NexTeraColors.BorderSubtle),
                                ) {
                                    Text(df.label, color = if (selected) Color.White else NexTeraColors.TextSecondary, style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                        OutlinedTextField(
                            value = uiState.questionInput,
                            onValueChange = onQuestionChanged,
                            label = { Text("Question to ask about a file (optional)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }

            // 4. Latest Answer with Citations
            uiState.latestAnswer?.let { ans ->
                item {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        color = NexTeraColors.SurfaceCard,
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.45f)),
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                "Answer from ${ans.fileName}",
                                style = MaterialTheme.typography.titleSmall,
                                color = Color.White,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(ans.providerUsed, style = MaterialTheme.typography.labelSmall, color = NexTeraColors.IndicatorGreen)
                            Text(ans.answer, style = MaterialTheme.typography.bodyMedium, color = Color.White)
                            Text(
                                "Citations: ${ans.citations.joinToString(", ")}",
                                style = MaterialTheme.typography.labelSmall,
                                color = NexTeraColors.TextSecondary,
                            )
                        }
                    }
                }
            }

            // 5. File Results List
            items(uiState.results, key = { it.id }) { file ->
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onRequestReadFile(file) },
                    color = NexTeraColors.SurfaceCard,
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, NexTeraColors.BorderSubtle),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                file.displayName,
                                style = MaterialTheme.typography.bodyMedium,
                                color = Color.White,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                "${file.extension.uppercase(Locale.ROOT)} • ${file.formattedSize()} • ${dateFmt.format(Date(file.lastModifiedMs))}",
                                style = MaterialTheme.typography.labelSmall,
                                color = NexTeraColors.TextSecondary,
                            )
                        }
                        Text("Ask →", style = MaterialTheme.typography.labelSmall, color = Color.White)
                    }
                }
            }
        }
    }
}
