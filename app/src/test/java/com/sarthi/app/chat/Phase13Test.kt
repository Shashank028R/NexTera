package com.sarthi.app.chat

import com.sarthi.app.gemini.GeminiRestClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase13Test {

    @Test
    fun splitsOlderTurnsForSummaryAndPreservesRecentContext() {
        val msgs = (1..14).map { i ->
            ChatMessageEntity(
                id = "m$i",
                conversationId = "c1",
                role = if (i % 2 == 1) "user" else "model",
                text = "Turn $i",
                createdAtMs = i.toLong(),
            )
        }
        val slice = ChatContextBuilder.splitForSummary(msgs, maxRecent = 10)
        assertEquals(4, slice.messagesToSummarize.size)
        assertEquals(10, slice.recentMessages.size)
        assertEquals("Turn 14", slice.recentMessages.last().text)

        val jsonTurns = ChatContextBuilder.buildContentsJson("Earlier summary", slice.recentMessages)
        // 2 synthetic summary turns + 10 recent turns = 12
        assertEquals(12, jsonTurns.size)
    }

    @Test
    fun parsesMarkdownHeadingsBulletsCodeBlocksAndParagraphs() {
        val md = """
            # Title
            Intro paragraph here.
            - First bullet
            - Second bullet
            ```kotlin
            println("hi")
            ```
        """.trimIndent()
        val blocks = ChatMarkdownParser.parse(md)
        assertTrue(blocks[0] is MarkdownBlock.Heading)
        assertTrue(blocks[1] is MarkdownBlock.Paragraph)
        assertTrue(blocks[2] is MarkdownBlock.Bullet)
        assertTrue(blocks[3] is MarkdownBlock.Bullet)
        assertTrue(blocks[4] is MarkdownBlock.CodeBlock)
        assertEquals("kotlin", (blocks[4] as MarkdownBlock.CodeBlock).language)
    }

    @Test
    fun parsesGeminiSseChunksAndSkipsThoughtOrDoneLines() {
        val client = GeminiRestClient()
        val dataLine = """data: {"candidates":[{"content":{"parts":[{"text":"thinking","thought":true},{"text":"Hello "},{"text":"world!"}]}}]}"""
        assertEquals("Hello world!", client.parseSseDataLine(dataLine))
        assertNull(client.parseSseDataLine("data: [DONE]"))
        assertNull(client.parseSseDataLine("event: ping"))
        assertNull(client.parseSseDataLine("data: {bad json"))
    }
}
