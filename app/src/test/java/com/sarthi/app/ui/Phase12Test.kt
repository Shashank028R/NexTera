package com.sarthi.app.ui

import com.sarthi.app.agent.TaskStatus
import com.sarthi.app.agent.TaskUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase12Test {

    @Test
    fun parsesComparisonTableMarkdown() {
        val raw = """
            | Model | Speed | Thinking |
            | --- | --- | --- |
            | 3.5 Lite | Fast | minimal-high |
            | 3.8 Flash | Slow | low-high |
        """.trimIndent()
        val card = ResultCardParser.parseFromText("1", "Models", raw)
        assertTrue(card is ResultCard.ComparisonTable)
        val table = card as ResultCard.ComparisonTable
        assertEquals(listOf("Model", "Speed", "Thinking"), table.headers)
        assertEquals(2, table.rows.size)
        assertEquals("3.5 Lite", table.rows[0][0])
    }

    @Test
    fun parsesBulletedAndNumberedLists() {
        val raw = """
            - Turn on dark theme
            - Lower screen brightness
            - Close idle apps
        """.trimIndent()
        val card = ResultCardParser.parseFromText("2", "Battery tips", raw)
        assertTrue(card is ResultCard.ListCard)
        assertEquals(3, (card as ResultCard.ListCard).items.size)
    }

    @Test
    fun fallsBackToAnswerWithSourcesOrPlainText() {
        val links = listOf(ResultSourceLink("Example", "https://example.com"))
        val withSources = ResultCardParser.parseFromText("3", "Q", "Simple answer.", links)
        assertTrue(withSources is ResultCard.AnswerWithSources)

        val brokenTable = "| only header |\n| not a sep |"
        val fallback = ResultCardParser.parseFromText("4", "Q", brokenTable)
        assertTrue(fallback is ResultCard.PlainText)
    }

    @Test
    fun convertsTaskStateIntoSummaryAndErrorCards() {
        val done = ResultCardParser.fromTaskState(
            "Open Bluetooth",
            TaskUiState(status = TaskStatus.DONE, currentStep = 2, summary = "Bluetooth open."),
        )
        assertTrue(done is ResultCard.TaskSummary)
        assertEquals(2, (done as ResultCard.TaskSummary).steps)

        val err = ResultCardParser.fromTaskState(
            "Search",
            TaskUiState(status = TaskStatus.ERROR, currentStep = 1, summary = "Rate limit (429)."),
        )
        assertTrue(err is ResultCard.ErrorCard)
        assertEquals("Wait & Retry", (err as ResultCard.ErrorCard).nextActionLabel)
    }

    @Test
    fun shareTextAndCompactBubbleWorkForAllSampleCards() {
        for (card in ResultCardParser.sampleCards()) {
            val shared = ResultCardParser.toPlainShareText(card)
            val compact = ResultCardParser.toCompactBubble(card)
            assertTrue(shared.isNotBlank())
            assertTrue(compact.header.isNotBlank())
            assertTrue(compact.body.isNotBlank())
        }
    }
}
