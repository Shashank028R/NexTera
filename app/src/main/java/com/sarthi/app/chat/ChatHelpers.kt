package com.sarthi.app.chat

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

data class ChatTurnSlice(
    val messagesToSummarize: List<ChatMessageEntity>,
    val recentMessages: List<ChatMessageEntity>,
)

object ChatContextBuilder {
    const val DEFAULT_MAX_RECENT_MESSAGES = 10

    fun splitForSummary(
        messages: List<ChatMessageEntity>,
        maxRecent: Int = DEFAULT_MAX_RECENT_MESSAGES,
    ): ChatTurnSlice {
        val relevant = messages.filter { it.role == "user" || it.role == "model" }
        if (relevant.size <= maxRecent) {
            return ChatTurnSlice(emptyList(), relevant)
        }
        val splitIndex = relevant.size - maxRecent
        return ChatTurnSlice(
            messagesToSummarize = relevant.subList(0, splitIndex),
            recentMessages = relevant.subList(splitIndex, relevant.size),
        )
    }

    /**
     * Builds Gemini `contents` preserving rolling summary of older turns so
     * follow-up questions keep context across restarts while saving quota.
     */
    fun buildContentsJson(
        summaryText: String,
        recentMessages: List<ChatMessageEntity>,
        latestImageBase64Jpeg: String? = null,
    ): JsonArray = buildJsonArray {
        if (summaryText.isNotBlank()) {
            add(
                buildJsonObject {
                    put("role", "user")
                    putJsonArray("parts") {
                        add(buildJsonObject { put("text", "Summary of earlier conversation:\n$summaryText") })
                    }
                },
            )
            add(
                buildJsonObject {
                    put("role", "model")
                    putJsonArray("parts") {
                        add(buildJsonObject { put("text", "Got it, I will keep that context in mind.") })
                    }
                },
            )
        }

        val lastUserIdx = recentMessages.indexOfLast { it.role == "user" }
        recentMessages.forEachIndexed { idx, msg ->
            val role = if (msg.role == "model") "model" else "user"
            add(
                buildJsonObject {
                    put("role", role)
                    putJsonArray("parts") {
                        if (idx == lastUserIdx && !latestImageBase64Jpeg.isNullOrBlank()) {
                            add(
                                buildJsonObject {
                                    put(
                                        "inlineData",
                                        buildJsonObject {
                                            put("mimeType", "image/jpeg")
                                            put("data", latestImageBase64Jpeg)
                                        },
                                    )
                                },
                            )
                        }
                        add(buildJsonObject { put("text", com.sarthi.app.providers.ChatModelTag.bodyOnly(msg.text)) })
                    }
                },
            )
        }
    }

    fun deriveConversationTitle(firstMessage: String): String {
        val clean = firstMessage.trim().replace(Regex("""\s+"""), " ")
        if (clean.isEmpty()) return "New chat"
        return if (clean.length > 36) clean.take(36) + "…" else clean
    }
}

sealed class MarkdownBlock {
    data class Heading(val text: String, val level: Int) : MarkdownBlock()
    data class CodeBlock(val code: String, val language: String = "") : MarkdownBlock()
    data class Bullet(val text: String) : MarkdownBlock()
    data class Paragraph(val text: String) : MarkdownBlock()
}

object ChatMarkdownParser {
    private val HEADING_REGEX = Regex("""^(#{1,3})\s+(.+)$""")
    private val BULLET_REGEX = Regex("""^(?:[-*•]|\d+[.)])\s+(.+)$""")

    fun parse(markdown: String): List<MarkdownBlock> {
        val blocks = mutableListOf<MarkdownBlock>()
        val lines = markdown.lines()
        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            val trimmed = line.trim()
            if (trimmed.startsWith("```")) {
                val lang = trimmed.removePrefix("```").trim()
                val codeLines = mutableListOf<String>()
                i++
                while (i < lines.size && !lines[i].trim().startsWith("```")) {
                    codeLines.add(lines[i])
                    i++
                }
                blocks.add(MarkdownBlock.CodeBlock(codeLines.joinToString("\n"), lang))
                i++
                continue
            }
            if (trimmed.isEmpty()) {
                i++
                continue
            }
            val heading = HEADING_REGEX.matchEntire(trimmed)
            if (heading != null) {
                blocks.add(MarkdownBlock.Heading(heading.groupValues[2], heading.groupValues[1].length))
                i++
                continue
            }
            val bullet = BULLET_REGEX.matchEntire(trimmed)
            if (bullet != null) {
                blocks.add(MarkdownBlock.Bullet(bullet.groupValues[1]))
                i++
                continue
            }
            val paraLines = mutableListOf(trimmed)
            i++
            while (i < lines.size) {
                val next = lines[i].trim()
                if (next.isEmpty() || next.startsWith("```") || HEADING_REGEX.matches(next) || BULLET_REGEX.matches(next)) {
                    break
                }
                paraLines.add(next)
                i++
            }
            blocks.add(MarkdownBlock.Paragraph(paraLines.joinToString(" ")))
        }
        return blocks
    }
}
