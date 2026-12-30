package com.sarthi.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.sarthi.app.R

/**
 * Tools tab: grouped monochrome cards for Find, Create, Automate, and History.
 */
@Composable
fun ToolsScreen(
    contentPadding: PaddingValues = PaddingValues(),
    onOpenFiles: () -> Unit,
    onOpenResearch: () -> Unit,
    onOpenImages: () -> Unit,
    onOpenVoiceStudio: () -> Unit = {},
    onOpenPdfEditor: () -> Unit = {},
    onOpenVideoGeneration: () -> Unit = {},
    onOpenRoutines: () -> Unit,
    onOpenReminders: () -> Unit,
    onOpenHistory: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(contentPadding)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = "Tools",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
            color = Color.White,
        )
        Text(
            text = "Find, create, automate, and review past tasks.",
            style = MaterialTheme.typography.bodySmall,
            color = NexTeraColors.TextSecondary,
            modifier = Modifier.padding(bottom = 4.dp),
        )

        SectionHeaderText("Find")
        ToolRowCard(
            iconRes = R.drawable.ic_line_files,
            title = "Files",
            subtitle = "Search phone PDF, DOCX, TXT metadata with tap-Allow summaries",
            onClick = onOpenFiles,
        )
        ToolRowCard(
            iconRes = R.drawable.ic_line_search,
            title = "Research",
            subtitle = "Read-only deep web reports with citations and .md / .pdf export",
            onClick = onOpenResearch,
        )

        SectionHeaderText("Create")
        ToolRowCard(
            iconRes = R.drawable.ic_line_image,
            title = "Images",
            subtitle = "Generate images using your saved Cloudflare or Gemini key",
            onClick = onOpenImages,
        )
        ToolRowCard(
            iconRes = R.drawable.ic_line_audio,
            title = "Voice Studio",
            subtitle = "Turn scripts into playable & downloadable WAV using prebuilt voices",
            onClick = onOpenVoiceStudio,
        )
        ToolRowCard(
            iconRes = R.drawable.ic_line_files,
            title = "PDF Editor",
            subtitle = "Merge, split, rotate, annotate, fill forms, sign & redact locally",
            onClick = onOpenPdfEditor,
        )
        ToolRowCard(
            iconRes = R.drawable.ic_line_play,
            title = "Video Generation",
            subtitle = "This feature is coming soon",
            onClick = onOpenVideoGeneration,
        )

        SectionHeaderText("Automate")
        ToolRowCard(
            iconRes = R.drawable.ic_line_bolt,
            title = "Routines",
            subtitle = "Saved commands & one-tap notification summary",
            onClick = onOpenRoutines,
        )
        ToolRowCard(
            iconRes = R.drawable.ic_line_bell,
            title = "Reminders",
            subtitle = "Scheduled notification reminders (safe & unattended)",
            onClick = onOpenReminders,
        )

        SectionHeaderText("History")
        ToolRowCard(
            iconRes = R.drawable.ic_line_history,
            title = "Task history",
            subtitle = "Past runs, steps, summaries, and result card previews",
            onClick = onOpenHistory,
        )
    }
}
