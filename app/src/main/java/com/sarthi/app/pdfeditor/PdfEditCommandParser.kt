package com.sarthi.app.pdfeditor

import java.util.Locale

/**
 * Deterministic, 100% on-device command parser for PDF edit descriptions (zero network calls).
 * Also provides pure helper functions for page selection and simple literal PDF text replacement.
 */
object PdfEditCommandParser {

    fun parsePageSelection(raw: String, maxPages: Int): List<Int> {
        if (maxPages <= 0) return emptyList()
        val result = mutableListOf<Int>()
        val parts = raw.replace("and", ",").split(",", ";", " ").map { it.trim() }.filter { it.isNotEmpty() }
        for (part in parts) {
            val range = part.split("-").map { it.trim() }
            if (range.size == 2) {
                val start = range[0].toIntOrNull()
                val end = range[1].toIntOrNull()
                if (start != null && end != null && start >= 1 && end >= start) {
                    for (p in start..end.coerceAtMost(maxPages)) {
                        if (p !in result) result.add(p)
                    }
                }
            } else {
                val single = part.toIntOrNull()
                if (single != null && single in 1..maxPages && single !in result) {
                    result.add(single)
                }
            }
        }
        return result
    }

    fun parse(
        description: String,
        maxPages: Int,
        currentPage: Int = 1,
        currentPageText: String = "",
    ): PdfEditOp? {
        val raw = description.trim()
        if (raw.isEmpty() || maxPages <= 0) return null
        val lower = raw.lowercase(Locale.ROOT).replace(Regex("""\s+"""), " ")

        // Merge
        if (Regex("""\b(merge|combine|join)\b""").containsMatchIn(lower)) {
            return PdfEditOp.Merge()
        }

        // Delete pages
        Regex("""^(?:delete|remove)\s+pages?\s+([0-9,\-\s]+)$""").matchEntire(lower)?.let { m ->
            val pages = parsePageSelection(m.groupValues[1], maxPages)
            if (pages.isNotEmpty()) return PdfEditOp.DeletePages(pages)
        }

        // Split / extract pages
        Regex("""^(?:split|extract|keep)\s+(?:only\s+)?pages?\s+([0-9,\-\s]+)$""").matchEntire(lower)?.let { m ->
            val pages = parsePageSelection(m.groupValues[1], maxPages)
            if (pages.isNotEmpty()) return PdfEditOp.Split(pages)
        }

        // Reorder pages
        Regex("""^reorder\s+(?:pages?\s+)?([0-9,\s]+)$""").matchEntire(lower)?.let { m ->
            val order = parsePageSelection(m.groupValues[1], maxPages)
            if (order.isNotEmpty()) return PdfEditOp.ReorderPages(order)
        }

        // Rotate pages
        Regex("""^rotate\s+(all\s+pages|pages?\s+[0-9,\-\s]+)?\s*(?:by\s+)?(90|180|270)(?:\s*(?:deg|degrees|°))?$""").matchEntire(lower)?.let { m ->
            val scope = m.groupValues[1].trim()
            val deg = m.groupValues[2].toIntOrNull() ?: return@let
            val pages = if (scope.isEmpty() || scope == "all pages") {
                emptyList()
            } else {
                parsePageSelection(scope.removePrefix("pages").removePrefix("page").trim(), maxPages)
            }
            return PdfEditOp.RotatePages(pages = pages, degrees = deg)
        }

        // Change the date to <newDate> (matches existing date on current page locally!)
        Regex("""^(?:change|update|set)\s+(?:the\s+)?date\s+(?:on\s+page\s+(\d+)\s+)?to\s+(.+)$""", RegexOption.IGNORE_CASE)
            .matchEntire(raw)?.let { m ->
                val page = m.groupValues[1].toIntOrNull()?.coerceIn(1, maxPages) ?: currentPage.coerceIn(1, maxPages)
                val newDate = m.groupValues[2].trim().trim('"', '\'')
                val existingDate = findFirstDate(currentPageText)
                if (newDate.isNotEmpty() && !existingDate.isNullOrBlank()) {
                    return PdfEditOp.ReplaceTextSimple(page = page, findText = existingDate, replaceText = newDate)
                }
            }

        // Replace text (quoted OR unquoted "replace X with Y" / "change X to Y" — UI MUST warn first!)
        Regex("""^(?:replace|change|update)\s+["'](.+?)["']\s+(?:with|to)\s+["'](.+?)["'](?:\s+on\s+page\s+(\d+))?$""", RegexOption.IGNORE_CASE)
            .matchEntire(raw)?.let { m ->
                val findText = m.groupValues[1]
                val replaceText = m.groupValues[2]
                val page = m.groupValues[3].toIntOrNull()?.coerceIn(1, maxPages) ?: currentPage.coerceIn(1, maxPages)
                if (findText.isNotEmpty()) {
                    return PdfEditOp.ReplaceTextSimple(page = page, findText = findText, replaceText = replaceText)
                }
            }
        Regex("""^(?:replace|change|update)\s+(.+?)\s+(?:with|to)\s+(.+?)(?:\s+on\s+page\s+(\d+))?$""", RegexOption.IGNORE_CASE)
            .matchEntire(raw)?.let { m ->
                val findText = m.groupValues[1].trim().trim('"', '\'')
                val replaceText = m.groupValues[2].trim().trim('"', '\'')
                val page = m.groupValues[3].toIntOrNull()?.coerceIn(1, maxPages) ?: currentPage.coerceIn(1, maxPages)
                if (findText.isNotEmpty() && replaceText.isNotEmpty() && !findText.equals("the date", ignoreCase = true)) {
                    return PdfEditOp.ReplaceTextSimple(page = page, findText = findText, replaceText = replaceText)
                }
            }

        // Add text (quoted OR unquoted)
        Regex("""^add\s+text\s+["'](.+?)["'](?:\s+(?:on|to)\s+page\s+(\d+))?(?:\s+at\s+(top|middle|center|bottom))?$""", RegexOption.IGNORE_CASE)
            .matchEntire(raw)?.let { m ->
                val text = m.groupValues[1].trim()
                val page = m.groupValues[2].toIntOrNull()?.coerceIn(1, maxPages) ?: currentPage.coerceIn(1, maxPages)
                val y = when (m.groupValues[3].lowercase(Locale.ROOT)) {
                    "middle", "center" -> 0.50f
                    "bottom" -> 0.88f
                    else -> 0.10f
                }
                if (text.isNotEmpty()) {
                    return PdfEditOp.AddText(page = page, text = text, yPercent = y)
                }
            }
        Regex("""^add\s+text\s+(.+?)(?:\s+(?:on|to)\s+page\s+(\d+))?(?:\s+at\s+(top|middle|center|bottom))?$""", RegexOption.IGNORE_CASE)
            .matchEntire(raw)?.let { m ->
                val text = m.groupValues[1].trim().trim('"', '\'')
                val page = m.groupValues[2].toIntOrNull()?.coerceIn(1, maxPages) ?: currentPage.coerceIn(1, maxPages)
                val y = when (m.groupValues[3].lowercase(Locale.ROOT)) {
                    "middle", "center" -> 0.50f
                    "bottom" -> 0.88f
                    else -> 0.10f
                }
                if (text.isNotEmpty()) {
                    return PdfEditOp.AddText(page = page, text = text, yPercent = y)
                }
            }

        // Highlight
        Regex("""^highlight(?:\s+(top|middle|center|bottom))?(?:\s+(?:of\s+|on\s+)?page\s+(\d+))?$""").matchEntire(lower)?.let { m ->
            val page = m.groupValues[2].toIntOrNull()?.coerceIn(1, maxPages) ?: currentPage.coerceIn(1, maxPages)
            val y = when (m.groupValues[1]) {
                "middle", "center" -> 0.48f
                "bottom" -> 0.82f
                else -> 0.16f
            }
            return PdfEditOp.Highlight(page = page, yPercent = y)
        }

        // Redact (true removal via pixel rasterization + metadata strip)
        Regex("""^redact(?:\s+(top|middle|center|bottom))?(?:\s+(?:of\s+|on\s+)?page\s+(\d+))?$""").matchEntire(lower)?.let { m ->
            val page = m.groupValues[2].toIntOrNull()?.coerceIn(1, maxPages) ?: currentPage.coerceIn(1, maxPages)
            val y = when (m.groupValues[1]) {
                "middle", "center" -> 0.46f
                "bottom" -> 0.80f
                else -> 0.16f
            }
            return PdfEditOp.RedactRegion(page = page, yPercent = y)
        }

        // Signature
        Regex("""^(?:add|insert)\s+signature(?:\s+(?:on|to)\s+page\s+(\d+))?$""").matchEntire(lower)?.let { m ->
            val page = m.groupValues[1].toIntOrNull()?.coerceIn(1, maxPages) ?: maxPages
            return PdfEditOp.InsertSignature(page = page)
        }

        return null
    }

    private val DATE_PATTERNS = listOf(
        Regex("""\b\d{4}-\d{2}-\d{2}\b"""),
        Regex("""\b\d{1,2}(?:st|nd|rd|th)?\s+(?:Jan|Feb|Mar|Apr|May|Jun|Jul|Aug|Sep|Sept|Oct|Nov|Dec)[a-z]*,?\s+\d{4}\b""", RegexOption.IGNORE_CASE),
        Regex("""\b(?:Jan|Feb|Mar|Apr|May|Jun|Jul|Aug|Sep|Sept|Oct|Nov|Dec)[a-z]*\s+\d{1,2}(?:st|nd|rd|th)?,?\s+\d{4}\b""", RegexOption.IGNORE_CASE),
        Regex("""\b\d{1,2}[/\-.]\d{1,2}[/\-.]\d{2,4}\b"""),
        Regex("""\b\d{1,2}[/\-.]\d{4}\b"""),
        Regex("""\b(?:Jan|Feb|Mar|Apr|May|Jun|Jul|Aug|Sep|Sept|Oct|Nov|Dec)[a-z]*\s+\d{4}\b""", RegexOption.IGNORE_CASE),
    )

    fun normalizeForMatch(s: String): String =
        s.lowercase(Locale.ROOT).replace(Regex("""\s+"""), " ").trim()

    fun findFirstDate(text: String): String? {
        if (text.isBlank()) return null
        for (p in DATE_PATTERNS) {
            p.find(text)?.value?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        }
        return null
    }

    /**
     * Replaces plain literal PDF string tokens in both `(text) Tj` and `[(a) 10 (b)] TJ`
     * inside an uncompressed content stream.
     * Returns (updatedContent, replacementCount). Does NOT pretend to handle subsetted/CID fonts.
     */
    fun replaceLiteralPdfText(
        content: String,
        findText: String,
        replaceText: String,
    ): Pair<String, Int> {
        if (findText.isEmpty() || content.isEmpty()) return content to 0
        val escFind = escapePdfLiteral(findText)
        val escReplace = escapePdfLiteral(replaceText)
        val tjRegex = Regex("""\(([^()\\]*(?:\\.[^()\\]*)*)\)(\s*Tj)""")
        var count = 0
        var updated = tjRegex.replace(content) { match ->
            val inner = match.groupValues[1]
            val suffix = match.groupValues[2]
            if (inner.contains(escFind)) {
                count++
                "(${inner.replace(escFind, escReplace)})$suffix"
            } else {
                match.value
            }
        }
        // Also inspect literal strings inside TJ arrays: [(Hello) -20 (World)] TJ
        val tjArrayRegex = Regex("""\[([^\]]*?)\](\s*TJ)""")
        val innerLiteral = Regex("""\(([^()\\]*(?:\\.[^()\\]*)*)\)""")
        updated = tjArrayRegex.replace(updated) { arrMatch ->
            val arrayBody = arrMatch.groupValues[1]
            val suffix = arrMatch.groupValues[2]
            val replacedBody = innerLiteral.replace(arrayBody) { lit ->
                val inner = lit.groupValues[1]
                if (inner.contains(escFind)) {
                    count++
                    "(${inner.replace(escFind, escReplace)})"
                } else {
                    lit.value
                }
            }
            if (replacedBody != arrayBody) "[$replacedBody]$suffix" else arrMatch.value
        }
        return updated to count
    }

    fun escapePdfLiteral(input: String): String = input
        .replace("\\", "\\\\")
        .replace("(", "\\(")
        .replace(")", "\\)")
}
