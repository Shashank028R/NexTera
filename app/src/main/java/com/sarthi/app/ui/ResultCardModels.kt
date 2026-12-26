package com.sarthi.app.ui

import com.sarthi.app.agent.TaskStatus
import com.sarthi.app.agent.TaskUiState
import com.sarthi.app.gemini.GroundedSource
import kotlinx.serialization.Serializable

@Serializable
data class ResultSourceLink(
    val title: String,
    val uri: String,
)

sealed class ResultCard {
    abstract val id: String
    abstract val title: String

    data class TaskSummary(
        override val id: String,
        val goal: String,
        val status: String,
        val steps: Int,
        val summary: String,
        val canRetry: Boolean = true,
    ) : ResultCard() {
        override val title: String = goal
    }

    data class AnswerWithSources(
        override val id: String,
        override val title: String,
        val answer: String,
        val sources: List<ResultSourceLink>,
    ) : ResultCard()

    data class ListCard(
        override val id: String,
        override val title: String,
        val items: List<String>,
        val sources: List<ResultSourceLink> = emptyList(),
    ) : ResultCard()

    data class ComparisonTable(
        override val id: String,
        override val title: String,
        val headers: List<String>,
        val rows: List<List<String>>,
        val sources: List<ResultSourceLink> = emptyList(),
    ) : ResultCard()

    data class ErrorCard(
        override val id: String,
        override val title: String,
        val message: String,
        val nextActionLabel: String? = null,
        val retryGoal: String? = null,
    ) : ResultCard()

    data class PlainText(
        override val id: String,
        override val title: String,
        val text: String,
    ) : ResultCard()
}

data class CompactBubbleContent(
    val header: String,
    val body: String,
    val sources: List<ResultSourceLink>,
    val isError: Boolean = false,
)

object ResultCardParser {
    private val BULLET_REGEX = Regex("""^(?:[-*•]|\d+[.)])\s+(.+)$""")
    private val TABLE_SEP_REGEX = Regex("""^\s*\|?\s*:?-{2,}:?\s*(\|\s*:?-{2,}:?\s*)+\|?\s*$""")

    fun parseFromText(
        id: String,
        title: String,
        rawText: String,
        sources: List<ResultSourceLink> = emptyList(),
    ): ResultCard {
        val cleanText = rawText.trim()
        if (cleanText.isEmpty()) {
            return ResultCard.PlainText(id = id, title = title, text = "No content returned.")
        }

        // 1. Try Markdown comparison table parsing first.
        parseTable(cleanText)?.let { (headers, rows) ->
            return ResultCard.ComparisonTable(
                id = id,
                title = title,
                headers = headers,
                rows = rows,
                sources = sources,
            )
        }

        // 2. Try bulleted / numbered list parsing (>= 2 list items).
        parseList(cleanText)?.let { items ->
            return ResultCard.ListCard(
                id = id,
                title = title,
                items = items,
                sources = sources,
            )
        }

        // 3. Answer with source links if sources are attached.
        if (sources.isNotEmpty()) {
            return ResultCard.AnswerWithSources(
                id = id,
                title = title,
                answer = cleanText,
                sources = sources,
            )
        }

        // 4. Safe fallback to plain text.
        return ResultCard.PlainText(
            id = id,
            title = title,
            text = cleanText,
        )
    }

    fun fromGroundedSearch(
        query: String,
        answer: String,
        sources: List<GroundedSource>,
    ): ResultCard {
        val links = sources
            .filter { it.uri.startsWith("https://") || it.uri.startsWith("http://") }
            .map { ResultSourceLink(it.title, it.uri) }
        return parseFromText(
            id = "search_${query.hashCode()}",
            title = query,
            rawText = answer,
            sources = links,
        )
    }

    fun fromTaskState(goal: String, state: TaskUiState): ResultCard? {
        val summary = state.summary?.trim().orEmpty()
        return when (state.status) {
            TaskStatus.DONE, TaskStatus.STOPPED, TaskStatus.PAUSED -> {
                ResultCard.TaskSummary(
                    id = "task_${goal.hashCode()}_${state.currentStep}",
                    goal = goal.ifBlank { "Task" },
                    status = state.status.name,
                    steps = state.currentStep,
                    summary = summary.ifEmpty { state.status.name },
                    canRetry = goal.isNotBlank(),
                )
            }

            TaskStatus.ERROR -> {
                val hint = when {
                    summary.contains("API key", ignoreCase = true) -> "Check API key in Settings"
                    summary.contains("Accessibility", ignoreCase = true) -> "Enable Accessibility"
                    summary.contains("429") || summary.contains("rate limit", ignoreCase = true) -> "Wait & Retry"
                    summary.contains("Timed out", ignoreCase = true) || summary.contains("Network", ignoreCase = true) -> "Retry"
                    else -> "Retry"
                }
                ResultCard.ErrorCard(
                    id = "err_${goal.hashCode()}_${state.currentStep}",
                    title = goal.ifBlank { "Task failed" },
                    message = summary.ifEmpty { "Something went wrong." },
                    nextActionLabel = hint,
                    retryGoal = goal.takeIf { it.isNotBlank() },
                )
            }

            else -> null
        }
    }

    fun toCompactBubble(card: ResultCard): CompactBubbleContent = when (card) {
        is ResultCard.TaskSummary -> CompactBubbleContent(
            header = "✦ ${card.status} • ${card.steps} step(s)",
            body = "${card.goal}\n${card.summary}".take(220),
            sources = emptyList(),
        )

        is ResultCard.AnswerWithSources -> CompactBubbleContent(
            header = "✦ ${card.title.take(40)}",
            body = card.answer.take(360),
            sources = card.sources,
        )

        is ResultCard.ListCard -> CompactBubbleContent(
            header = "✦ ${card.title.take(40)}",
            body = card.items.take(5).joinToString("\n") { "• $it" }.take(360),
            sources = card.sources,
        )

        is ResultCard.ComparisonTable -> {
            val preview = buildString {
                append(card.headers.joinToString(" | "))
                card.rows.take(4).forEach { row ->
                    append("\n")
                    append(row.joinToString(" | "))
                }
            }
            CompactBubbleContent(
                header = "✦ ${card.title.take(40)}",
                body = preview.take(360),
                sources = card.sources,
            )
        }

        is ResultCard.ErrorCard -> CompactBubbleContent(
            header = "⚠ ${card.title.take(36)}",
            body = buildString {
                append(card.message)
                card.nextActionLabel?.let { append("\nNext: $it") }
            }.take(260),
            sources = emptyList(),
            isError = true,
        )

        is ResultCard.PlainText -> CompactBubbleContent(
            header = "✦ ${card.title.take(40)}",
            body = card.text.take(360),
            sources = emptyList(),
        )
    }

    fun toPlainShareText(card: ResultCard): String = when (card) {
        is ResultCard.TaskSummary -> "${card.goal}\nStatus: ${card.status} (${card.steps} steps)\n${card.summary}"
        is ResultCard.AnswerWithSources -> buildString {
            append("${card.title}\n\n${card.answer}")
            if (card.sources.isNotEmpty()) {
                append("\n\nSources:\n")
                card.sources.forEach { append("- ${it.title}: ${it.uri}\n") }
            }
        }.trimEnd()

        is ResultCard.ListCard -> buildString {
            append("${card.title}\n")
            card.items.forEachIndexed { idx, item -> append("${idx + 1}. $item\n") }
            if (card.sources.isNotEmpty()) {
                append("\nSources:\n")
                card.sources.forEach { append("- ${it.title}: ${it.uri}\n") }
            }
        }.trimEnd()

        is ResultCard.ComparisonTable -> buildString {
            append("${card.title}\n")
            append(card.headers.joinToString(" | "))
            card.rows.forEach { append("\n${it.joinToString(" | ")}") }
            if (card.sources.isNotEmpty()) {
                append("\n\nSources:\n")
                card.sources.forEach { append("- ${it.title}: ${it.uri}\n") }
            }
        }.trimEnd()

        is ResultCard.ErrorCard -> "${card.title}\nError: ${card.message}" +
            (card.nextActionLabel?.let { "\nNext: $it" } ?: "")

        is ResultCard.PlainText -> "${card.title}\n${card.text}"
    }

    fun sampleCards(): List<ResultCard> = listOf(
        ResultCard.TaskSummary(
            id = "sample_task",
            goal = "Open Bluetooth settings",
            status = "DONE",
            steps = 2,
            summary = "Bluetooth settings opened and verified on screen.",
            canRetry = true,
        ),
        ResultCard.AnswerWithSources(
            id = "sample_answer",
            title = "What is Kotlin?",
            answer = "Kotlin is a concise, null-safe modern language used officially for Android apps and multiplatform services.",
            sources = listOf(
                ResultSourceLink("kotlinlang.org", "https://kotlinlang.org"),
                ResultSourceLink("developer.android.com", "https://developer.android.com/kotlin"),
            ),
        ),
        ResultCard.ListCard(
            id = "sample_list",
            title = "Top battery-saving tips",
            items = listOf(
                "Turn on adaptive brightness.",
                "Close idle voice sessions after 5 minutes.",
                "Limit continuous background screen sharing.",
            ),
        ),
        ResultCard.ComparisonTable(
            id = "sample_table",
            title = "Planner model comparison",
            headers = listOf("Model", "Speed", "Thinking"),
            rows = listOf(
                listOf("3.5 Flash-Lite", "Fast (~1s)", "minimal–high"),
                listOf("3.8 Flash", "Slower", "low–high"),
            ),
        ),
        ResultCard.ErrorCard(
            id = "sample_error",
            title = "Search web",
            message = "Rate limit (HTTP 429) reached temporarily.",
            nextActionLabel = "Wait & Retry",
            retryGoal = "Search latest Android news",
        ),
        ResultCard.PlainText(
            id = "sample_plain",
            title = "Plain text fallback",
            text = "When structured parsing is not applicable, NexTera displays a clean readable plain-text card.",
        ),
    )

    private fun parseTable(text: String): Pair<List<String>, List<List<String>>>? {
        val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val sepIdx = lines.indexOfFirst { TABLE_SEP_REGEX.matches(it) }
        if (sepIdx <= 0 || sepIdx >= lines.lastIndex) return null
        val headers = splitTableRow(lines[sepIdx - 1])
        if (headers.size < 2) return null
        val rows = lines.drop(sepIdx + 1)
            .takeWhile { it.contains("|") }
            .map { splitTableRow(it) }
            .filter { it.isNotEmpty() }
            .map { row ->
                if (row.size < headers.size) {
                    row + List(headers.size - row.size) { "" }
                } else {
                    row.take(headers.size)
                }
            }
        if (rows.isEmpty()) return null
        return headers to rows
    }

    private fun splitTableRow(line: String): List<String> =
        line.trim().trim('|').split('|').map { it.trim() }

    private fun parseList(text: String): List<String>? {
        val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val items = lines.mapNotNull { line -> BULLET_REGEX.matchEntire(line)?.groupValues?.get(1)?.trim() }
        return if (items.size >= 2 && items.size >= lines.size / 2) items else null
    }
}
