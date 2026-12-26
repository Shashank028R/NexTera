package com.sarthi.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/**
 * Reusable Material 3 Result Card renderer supporting light mode, dark mode,
 * and large font scaling cleanly without clipping.
 */
@Composable
fun ResultCardView(
    card: ResultCard,
    onCopy: (String) -> Unit,
    onShare: (String) -> Unit,
    onOpenLink: (String) -> Unit,
    onRetry: (String) -> Unit = {},
    onDismiss: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val containerColor = when (card) {
        is ResultCard.ErrorCard -> MaterialTheme.colorScheme.errorContainer
        is ResultCard.TaskSummary -> if (card.status == "DONE") {
            MaterialTheme.colorScheme.secondaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceVariant
        }

        else -> MaterialTheme.colorScheme.surfaceVariant
    }
    val contentColor = when (card) {
        is ResultCard.ErrorCard -> MaterialTheme.colorScheme.onErrorContainer
        is ResultCard.TaskSummary -> if (card.status == "DONE") {
            MaterialTheme.colorScheme.onSecondaryContainer
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        }

        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(
            containerColor = containerColor,
            contentColor = contentColor,
        ),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // Header row
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top,
            ) {
                Text(
                    text = card.title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                if (onDismiss != null) {
                    TextButton(onClick = onDismiss) {
                        Text("✕")
                    }
                }
            }

            // Body by card type
            when (card) {
                is ResultCard.TaskSummary -> {
                    Surface(
                        color = MaterialTheme.colorScheme.background.copy(alpha = 0.45f),
                        shape = RoundedCornerShape(50),
                    ) {
                        Text(
                            text = "${card.status} • ${card.steps} step(s)",
                            style = MaterialTheme.typography.labelMedium,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        )
                    }
                    Text(card.summary, style = MaterialTheme.typography.bodyMedium)
                }

                is ResultCard.AnswerWithSources -> {
                    Text(card.answer, style = MaterialTheme.typography.bodyMedium)
                    SourceLinksRow(card.sources, onOpenLink)
                }

                is ResultCard.ListCard -> {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        card.items.forEachIndexed { idx, item ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.Top,
                            ) {
                                Text(
                                    text = "${idx + 1}.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.width(24.dp),
                                )
                                Text(
                                    text = item,
                                    style = MaterialTheme.typography.bodyMedium,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                    }
                    SourceLinksRow(card.sources, onOpenLink)
                }

                is ResultCard.ComparisonTable -> {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                    ) {
                        Row(
                            modifier = Modifier
                                .background(MaterialTheme.colorScheme.primaryContainer)
                                .padding(vertical = 8.dp, horizontal = 8.dp),
                        ) {
                            card.headers.forEach { header ->
                                Text(
                                    text = header,
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier
                                        .widthIn(min = 104.dp)
                                        .padding(end = 12.dp),
                                )
                            }
                        }
                        HorizontalDivider()
                        card.rows.forEachIndexed { rowIdx, row ->
                            val rowBg = if (rowIdx % 2 == 0) {
                                MaterialTheme.colorScheme.surface.copy(alpha = 0.5f)
                            } else {
                                MaterialTheme.colorScheme.surface.copy(alpha = 0.2f)
                            }
                            Row(
                                modifier = Modifier
                                    .background(rowBg)
                                    .padding(vertical = 8.dp, horizontal = 8.dp),
                            ) {
                                row.forEach { cell ->
                                    Text(
                                        text = cell,
                                        style = MaterialTheme.typography.bodyMedium,
                                        modifier = Modifier
                                            .widthIn(min = 104.dp)
                                            .padding(end = 12.dp),
                                    )
                                }
                            }
                            HorizontalDivider()
                        }
                    }
                    SourceLinksRow(card.sources, onOpenLink)
                }

                is ResultCard.ErrorCard -> {
                    Text(card.message, style = MaterialTheme.typography.bodyMedium)
                    card.nextActionLabel?.let { label ->
                        Text(
                            text = "Suggested next step: $label",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }

                is ResultCard.PlainText -> {
                    Text(card.text, style = MaterialTheme.typography.bodyMedium)
                }
            }

            // Action row (Copy, Share, Retry / Next action)
            val shareText = ResultCardParser.toPlainShareText(card)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = { onCopy(shareText) }) {
                    Text("Copy")
                }
                TextButton(onClick = { onShare(shareText) }) {
                    Text("Share")
                }
                Spacer(modifier = Modifier.weight(1f))
                if (card is ResultCard.TaskSummary && card.canRetry) {
                    OutlinedButton(onClick = { onRetry(card.goal) }) {
                        Text("Retry")
                    }
                } else if (card is ResultCard.ErrorCard && !card.retryGoal.isNullOrBlank()) {
                    Button(onClick = { onRetry(card.retryGoal) }) {
                        Text(card.nextActionLabel ?: "Retry")
                    }
                }
            }
        }
    }
}

@Composable
private fun SourceLinksRow(
    sources: List<ResultSourceLink>,
    onOpenLink: (String) -> Unit,
) {
    if (sources.isEmpty()) return
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        for (source in sources) {
            OutlinedButton(onClick = { onOpenLink(source.uri) }) {
                Text("↗ ${source.title}", style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}
