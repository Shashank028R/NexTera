package com.sarthi.app.research

import android.content.Context
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint

/**
 * Dependency-free PDF exporter using Android's built-in PdfDocument API.
 */
object ResearchPdfExporter {
    private const val PAGE_WIDTH = 595 // A4 points
    private const val PAGE_HEIGHT = 842
    private const val MARGIN = 40f

    fun exportToUri(context: Context, report: ResearchReport, uri: Uri): Boolean = runCatching {
        val plainText = ResearchReportFormatter.toMarkdown(report)
            .replace("# ", "")
            .replace("## ", "")
            .replace("### ", "")
            .replace("**", "")
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 11f
            typeface = Typeface.SANS_SERIF
        }
        val contentWidth = (PAGE_WIDTH - MARGIN * 2).toInt()
        val usableHeight = (PAGE_HEIGHT - MARGIN * 2).toInt()

        val fullLayout = StaticLayout.Builder
            .obtain(plainText, 0, plainText.length, paint, contentWidth)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setLineSpacing(2f, 1.15f)
            .build()

        val document = PdfDocument()
        try {
            var lineIdx = 0
            var pageNum = 1
            while (lineIdx < fullLayout.lineCount) {
                val pageInfo = PdfDocument.PageInfo.Builder(PAGE_WIDTH, PAGE_HEIGHT, pageNum).create()
                val page = document.startPage(pageInfo)
                val canvas = page.canvas
                canvas.save()
                canvas.translate(MARGIN, MARGIN)
                val startTop = fullLayout.getLineTop(lineIdx)
                var endLine = lineIdx
                while (endLine < fullLayout.lineCount &&
                    fullLayout.getLineBottom(endLine) - startTop <= usableHeight
                ) {
                    endLine++
                }
                if (endLine == lineIdx) endLine++
                canvas.clipRect(0, 0, contentWidth, usableHeight)
                canvas.translate(0f, -startTop.toFloat())
                fullLayout.draw(canvas)
                canvas.restore()
                document.finishPage(page)
                lineIdx = endLine
                pageNum++
            }
            context.contentResolver.openOutputStream(uri)?.use { out ->
                document.writeTo(out)
            } ?: return false
        } finally {
            document.close()
        }
        true
    }.getOrDefault(false)
}
