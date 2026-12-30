package com.sarthi.app.pdfeditor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PdfEditorTest {

    @Test
    fun parsesPageRangesAndDeduplicatesClampedToMax() {
        assertEquals(listOf(1, 2, 3, 5), PdfEditCommandParser.parsePageSelection("1-3, 5", maxPages = 6))
        assertEquals(listOf(2, 3, 4), PdfEditCommandParser.parsePageSelection("2-9", maxPages = 4))
        assertEquals(listOf(3, 1, 2), PdfEditCommandParser.parsePageSelection("3, 1, 2, 1", maxPages = 4))
        assertTrue(PdfEditCommandParser.parsePageSelection("99", maxPages = 3).isEmpty())
    }

    @Test
    fun parsesAllSupportedLocalPdfCommands() {
        assertEquals(PdfEditOp.Merge(), PdfEditCommandParser.parse("merge PDFs", maxPages = 4))
        assertEquals(PdfEditOp.DeletePages(listOf(2, 4)), PdfEditCommandParser.parse("delete pages 2, 4", maxPages = 5))
        assertEquals(PdfEditOp.Split(listOf(1, 2, 3)), PdfEditCommandParser.parse("split pages 1-3", maxPages = 5))
        assertEquals(PdfEditOp.ReorderPages(listOf(3, 1, 2)), PdfEditCommandParser.parse("reorder pages 3, 1, 2", maxPages = 3))
        assertEquals(PdfEditOp.RotatePages(listOf(2), 90), PdfEditCommandParser.parse("rotate page 2 90", maxPages = 3))
        assertEquals(PdfEditOp.RotatePages(emptyList(), 180), PdfEditCommandParser.parse("rotate all pages 180", maxPages = 3))

        val addText = PdfEditCommandParser.parse("""add text "Approved" on page 2 at bottom""", maxPages = 4) as PdfEditOp.AddText
        assertEquals(2, addText.page)
        assertEquals("Approved", addText.text)
        assertEquals(0.88f, addText.yPercent, 0.001f)

        val highlight = PdfEditCommandParser.parse("highlight middle page 1", maxPages = 4) as PdfEditOp.Highlight
        assertEquals(1, highlight.page)
        assertEquals(0.48f, highlight.yPercent, 0.001f)

        val redact = PdfEditCommandParser.parse("redact top page 3", maxPages = 4) as PdfEditOp.RedactRegion
        assertEquals(3, redact.page)
        assertEquals(0.16f, redact.yPercent, 0.001f)

        val replace = PdfEditCommandParser.parse("""replace "Draft" with "Final" on page 1""", maxPages = 4) as PdfEditOp.ReplaceTextSimple
        assertEquals("Draft", replace.findText)
        assertEquals("Final", replace.replaceText)
        assertEquals(1, replace.page)

        val sig = PdfEditCommandParser.parse("insert signature on page 3", maxPages = 3) as PdfEditOp.InsertSignature
        assertEquals(3, sig.page)

        assertNull(PdfEditCommandParser.parse("summarize this file", maxPages = 3))
    }

    @Test
    fun replacesSimpleLiteralPdfTextTokensSafely() {
        val stream = "BT /F1 12 Tf 72 720 Td (Status: Draft) Tj (Copy (1)) Tj ET"
        val (updated, count) = PdfEditCommandParser.replaceLiteralPdfText(stream, "Draft", "Final")
        assertEquals(1, count)
        assertTrue(updated.contains("(Status: Final) Tj"))
        assertTrue(updated.contains("(Copy (1)) Tj"))

        val (unchanged, zero) = PdfEditCommandParser.replaceLiteralPdfText(stream, "Missing", "X")
        assertEquals(0, zero)
        assertEquals(stream, unchanged)

        // TJ array string replacement
        val tjArray = "BT [(Date: ) -10 (12 Dec 2026)] TJ ET"
        val (updatedTj, countTj) = PdfEditCommandParser.replaceLiteralPdfText(tjArray, "12 Dec 2026", "28 Dec 2026")
        assertEquals(1, countTj)
        assertTrue(updatedTj.contains("(28 Dec 2026)"))
    }

    @Test
    fun parsesDateChangeAndUnquotedReplaceCommands() {
        val pageText = "Invoice #42\nIssued on 12 Dec 2026\nTotal: Rs. 500"
        val dateOp = PdfEditCommandParser.parse(
            description = "change the date to 28 Dec 2026",
            maxPages = 2,
            currentPage = 1,
            currentPageText = pageText,
        ) as PdfEditOp.ReplaceTextSimple
        assertEquals("12 Dec 2026", dateOp.findText)
        assertEquals("28 Dec 2026", dateOp.replaceText)
        assertEquals(1, dateOp.page)

        val unquoted = PdfEditCommandParser.parse(
            description = "replace Draft with Final on page 2",
            maxPages = 3,
        ) as PdfEditOp.ReplaceTextSimple
        assertEquals("Draft", unquoted.findText)
        assertEquals("Final", unquoted.replaceText)
        assertEquals(2, unquoted.page)
    }

    @Test
    fun htmlSanitizerStripsScriptsIframesHandlersAndExtractsCodeFence() {
        val raw = """
            ```html
            <div>
              <h1>Invoice</h1>
              <script>alert('xss')</script>
              <iframe src="https://evil.example"></iframe>
              <p onclick="steal()">Date: 28 Dec 2026</p>
              <a href="javascript:bad()">Link</a>
            </div>
            ```
        """.trimIndent()
        val clean = HtmlSanitizer.extractHtmlBlock(raw)
        assertTrue(clean.contains("Date: 28 Dec 2026"))
        assertTrue(clean.contains("<!DOCTYPE html>"))
        assertTrue(!clean.contains("<script", ignoreCase = true))
        assertTrue(!clean.contains("<iframe", ignoreCase = true))
        assertTrue(!clean.contains("onclick", ignoreCase = true))
        assertTrue(!clean.contains("javascript:", ignoreCase = true))
    }

    @Test
    fun escapesSpecialPdfLiteralCharacters() {
        assertEquals("""a\(b\)\\c\\d""", PdfEditCommandParser.escapePdfLiteral("""a(b)\c\d"""))
        assertEquals("""hello \(world\)""", PdfEditCommandParser.escapePdfLiteral("hello (world)"))
        assertEquals("""slash \\ here""", PdfEditCommandParser.escapePdfLiteral("""slash \ here"""))
        assertEquals("""line1\nline2\rline3""", PdfEditCommandParser.escapePdfLiteral("line1\nline2\rline3"))
    }

    @Test
    fun handlesBracketsAndNestedParensInPdfLiteralReplacement() {
        // Brackets inside a TJ array must NOT terminate scanning early!
        val tjWithBrackets = "BT [(Price [INR]) -10 (Status: Draft)] TJ ET"
        val (updatedTj, countTj) = PdfEditCommandParser.replaceLiteralPdfText(tjWithBrackets, "Draft", "Final")
        assertEquals(1, countTj)
        assertTrue(updatedTj.contains("(Price [INR])"))
        assertTrue(updatedTj.contains("(Status: Final)"))

        // Nested balanced parens + brackets inside Tj
        val nested = "BT (Copy (1) [Draft]) Tj ET"
        val (updatedNested, countNested) = PdfEditCommandParser.replaceLiteralPdfText(nested, "Draft", "Final")
        assertEquals(1, countNested)
        assertEquals("BT (Copy (1) [Final]) Tj ET", updatedNested)

        // Replacement containing parens & brackets must be properly escaped
        val (escapedOut, escapedCount) = PdfEditCommandParser.replaceLiteralPdfText(
            "BT (Tag: Old) Tj ET",
            "Old",
            "New (v2) [OK]",
        )
        assertEquals(1, escapedCount)
        assertEquals("""BT (Tag: New \(v2\) [OK]) Tj ET""", escapedOut)
    }

    @Test
    fun detectsHindiAndUnicodeAndPreservesHindiInSanitizedHtml() {
        assertTrue(PdfEditCommandParser.needsUnicodeRendering("नमस्ते दुनिया"))
        assertTrue(PdfEditCommandParser.needsUnicodeRendering("कुल राशि ₹1,250"))
        assertTrue(!PdfEditCommandParser.needsUnicodeRendering("Invoice [2026] (Final)"))

        // Non-Latin replacement must NOT corrupt raw ISO-8859-1 PDF streams
        val asciiStream = "BT (Hello Draft) Tj ET"
        val (unchanged, count) = PdfEditCommandParser.replaceLiteralPdfText(asciiStream, "Draft", "नमस्ते")
        assertEquals(0, count)
        assertEquals(asciiStream, unchanged)

        val rawHindiHtml = """
            <h2>हिंदी चालान</h2>
            <p>ग्राहक: राहुल शर्मा • कुल: ₹1,500 [भुगतान शेष]</p>
            <div class="page-break"></div>
            <p>पृष्ठ 2: धन्यवाद</p>
            <script>alert('xss')</script>
        """.trimIndent()
        val safe = HtmlSanitizer.extractHtmlBlock(rawHindiHtml)
        assertTrue(safe.contains("हिंदी चालान"))
        assertTrue(safe.contains("₹1,500"))
        assertTrue(safe.contains("पृष्ठ 2: धन्यवाद"))
        assertTrue(safe.contains("Noto Sans Devanagari"))
        assertTrue(safe.contains("@page"))
        assertTrue(safe.contains("page-break"))
        assertTrue(!safe.contains("<script", ignoreCase = true))

        val prompt = HtmlSanitizer.buildCreatePdfPrompt("2 page Hindi invoice with ₹500")
        assertTrue(prompt.contains("Noto Sans Devanagari"))
        assertTrue(prompt.contains("page-break"))
        assertTrue(prompt.contains("2 page Hindi invoice with ₹500"))
    }

    @Test
    fun rejectsEmptyHtmlAndDetectsBlankVsVisiblePdfPixels() {
        assertTrue(!HtmlSanitizer.hasMeaningfulContent(""))
        assertTrue(!HtmlSanitizer.hasMeaningfulContent("   <html><head><style>body{color:red}</style></head><body><!-- comment --></body></html>"))
        assertTrue(!HtmlSanitizer.hasMeaningfulContent("<script>alert(1)</script>"))
        assertTrue(HtmlSanitizer.hasMeaningfulContent("<p>हिंदी चालान</p>"))
        assertTrue(HtmlSanitizer.hasMeaningfulContent("<table><tr><td>A</td></tr></table>"))
        assertTrue(HtmlSanitizer.hasMeaningfulContent("<img src=\"data:image/png;base64,abc\" />"))

        val allWhite = IntArray(10_000) { 0xFFFFFFFF.toInt() }
        assertTrue(!HtmlToPdfRenderer.hasVisibleContentPixels(allWhite))

        val withTextPixels = IntArray(10_000) { 0xFFFFFFFF.toInt() }
        for (i in 0 until 120) withTextPixels[i] = 0xFF111111.toInt()
        assertTrue(HtmlToPdfRenderer.hasVisibleContentPixels(withTextPixels))
    }

    @Test
    fun sanitizerInjectsViewportAndFullWidthOverrideEvenOnFullHtmlDocs() {
        val aiHtml = """
            <!DOCTYPE html>
            <html>
            <head><style>body { width: 210mm; max-width: 780px; margin: 0; }</style></head>
            <body><h1>हिंदी चालान</h1><table><tr><td>Item</td><td>₹1,500</td></tr></table></body>
            </html>
        """.trimIndent()
        val safe = HtmlSanitizer.sanitize(aiHtml)
        assertTrue(safe.contains("name=\"viewport\""))
        assertTrue(safe.contains("box-sizing: border-box"))
        assertTrue(safe.contains("nextera-print-override"))
        assertTrue(safe.contains("width: 100% !important"))
        assertTrue(safe.contains("Noto Sans Devanagari"))
    }

    @Test
    fun a4RenderMetricsStayConsistentAcrossDeviceDensities() {
        for (d in listOf(2.0f, 2.625f, 3.0f, 3.5f)) {
            val m = HtmlToPdfRenderer.computeA4RenderMetrics(density = d)
            // Scaled slice height must match A4 1190x1684 aspect ratio within 3 px on every phone DPI.
            val scaledH = m.sliceHeightPx * m.bmpScale
            assertTrue("Expected ~1684px for density=$d, got $scaledH", kotlin.math.abs(scaledH - 1684f) <= 3f)
            assertEquals(1190, m.bmpTargetW)
            assertEquals(1684, m.bmpTargetH)
        }
    }
}
