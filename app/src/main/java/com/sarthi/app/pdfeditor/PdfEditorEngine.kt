package com.sarthi.app.pdfeditor

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfRenderer
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.net.Uri
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.provider.OpenableColumns
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.multipdf.PDFMergerUtility
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDDocumentInformation
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import com.tom_roush.pdfbox.pdmodel.graphics.state.PDExtendedGraphicsState
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID

/**
 * On-device PDF editor powered by Apache 2.0 `com.tom-roush:pdfbox-android:2.0.27.0`
 * and Android's built-in `PdfRenderer` for previews and true pixel-level redaction.
 *
 * Never overwrites the user's original PDF; every edit outputs a fresh working copy.
 */
object PdfEditorEngine {

    @Volatile
    private var initialized = false

    fun ensureInitialized(context: Context) {
        if (!initialized) {
            synchronized(this) {
                if (!initialized) {
                    PDFBoxResourceLoader.init(context.applicationContext)
                    initialized = true
                }
            }
        }
    }

    fun tempDir(context: Context): File = File(context.cacheDir, "pdf_editor").apply { mkdirs() }

    fun clearTempFiles(context: Context) {
        runCatching { tempDir(context).listFiles()?.forEach { it.delete() } }
    }

    fun queryDisplayName(context: Context, uri: Uri): String {
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: "document.pdf"
    }

    suspend fun copyUriToWorkingFile(context: Context, uri: Uri, prefix: String = "src"): File =
        withContext(Dispatchers.IO) {
            val out = File(tempDir(context), "${prefix}_${UUID.randomUUID().toString().take(8)}.pdf")
            context.contentResolver.openInputStream(uri)?.use { input ->
                out.outputStream().use { output -> input.copyTo(output) }
            } ?: error("Could not read selected PDF.")
            out
        }

    suspend fun inspectFile(context: Context, file: File): PdfDocInfo = withContext(Dispatchers.IO) {
        ensureInitialized(context)
        PDDocument.load(file).use { doc ->
            val fields = doc.documentCatalog.acroForm?.fields?.map { field ->
                PdfFormFieldInfo(
                    name = field.fullyQualifiedName.orEmpty(),
                    currentValue = field.valueAsString.orEmpty(),
                    isReadOnly = field.isReadOnly,
                )
            }?.filter { it.name.isNotBlank() }.orEmpty()
            val info = doc.documentInformation
            val hasMeta = !info.author.isNullOrBlank() ||
                !info.title.isNullOrBlank() ||
                !info.subject.isNullOrBlank() ||
                !info.keywords.isNullOrBlank()
            PdfDocInfo(
                pageCount = doc.numberOfPages,
                formFields = fields,
                hasMetadata = hasMeta,
            )
        }
    }

    suspend fun extractPageText(
        context: Context,
        file: File,
        page: Int,
        maxChars: Int = 3_000,
    ): String = withContext(Dispatchers.IO) {
        ensureInitialized(context)
        runCatching {
            PDDocument.load(file).use { doc ->
                val safePage = page.coerceIn(1, doc.numberOfPages.coerceAtLeast(1))
                val stripper = PDFTextStripper().apply {
                    startPage = safePage
                    endPage = safePage
                }
                stripper.getText(doc).orEmpty().trim().take(maxChars)
            }
        }.getOrDefault("")
    }

    suspend fun applyOperation(
        context: Context,
        sourceFile: File,
        op: PdfEditOp,
        extraMergeFiles: List<File> = emptyList(),
        signatureBitmap: Bitmap? = null,
    ): PdfEditResult = withContext(Dispatchers.IO) {
        ensureInitialized(context)
        val outFile = File(tempDir(context), "edit_${System.currentTimeMillis()}.pdf")

        when (op) {
            is PdfEditOp.Merge -> {
                require(extraMergeFiles.isNotEmpty()) { "Pick at least one extra PDF to merge." }
                val merger = PDFMergerUtility().apply {
                    destinationFileName = outFile.absolutePath
                    addSource(sourceFile)
                    extraMergeFiles.forEach { addSource(it) }
                }
                merger.mergeDocuments(MemoryUsageSetting.setupTempFileOnly())
                val count = PDDocument.load(outFile).use { it.numberOfPages }
                PdfEditResult(
                    outputFile = outFile,
                    message = "Merged ${1 + extraMergeFiles.size} PDFs ($count total pages).",
                    newPageCount = count,
                )
            }

            is PdfEditOp.Split -> {
                PDDocument.load(sourceFile).use { src ->
                    val valid = op.pages.filter { it in 1..src.numberOfPages }.distinct()
                    require(valid.isNotEmpty()) { "No valid pages selected to keep." }
                    PDDocument().use { dst ->
                        valid.forEach { p -> dst.importPage(src.getPage(p - 1)) }
                        dst.save(outFile)
                        PdfEditResult(outFile, "Extracted page(s) ${valid.joinToString(", ")}.", newPageCount = dst.numberOfPages)
                    }
                }
            }

            is PdfEditOp.DeletePages -> {
                PDDocument.load(sourceFile).use { doc ->
                    val toDelete = op.pages.filter { it in 1..doc.numberOfPages }.distinct().sortedDescending()
                    require(toDelete.isNotEmpty()) { "No valid pages specified to delete." }
                    require(toDelete.size < doc.numberOfPages) { "Cannot delete every page of the PDF." }
                    toDelete.forEach { doc.removePage(it - 1) }
                    doc.save(outFile)
                    PdfEditResult(
                        outFile,
                        "Deleted page(s) ${toDelete.sorted().joinToString(", ")} (${doc.numberOfPages} remaining).",
                        newPageCount = doc.numberOfPages,
                    )
                }
            }

            is PdfEditOp.ReorderPages -> {
                PDDocument.load(sourceFile).use { src ->
                    val valid = op.newOrder.filter { it in 1..src.numberOfPages }.distinct()
                    require(valid.isNotEmpty()) { "Provide valid 1-based page numbers." }
                    PDDocument().use { dst ->
                        valid.forEach { p -> dst.importPage(src.getPage(p - 1)) }
                        // Append any unmentioned pages in original order so nothing is silently lost.
                        for (p in 1..src.numberOfPages) {
                            if (p !in valid) dst.importPage(src.getPage(p - 1))
                        }
                        dst.save(outFile)
                        PdfEditResult(
                            outFile,
                            "Reordered pages starting with ${valid.joinToString(", ")}.",
                            newPageCount = dst.numberOfPages,
                        )
                    }
                }
            }

            is PdfEditOp.RotatePages -> {
                PDDocument.load(sourceFile).use { doc ->
                    val targetPages = if (op.pages.isEmpty()) {
                        (1..doc.numberOfPages).toList()
                    } else {
                        op.pages.filter { it in 1..doc.numberOfPages }.distinct()
                    }
                    require(targetPages.isNotEmpty()) { "No valid pages selected to rotate." }
                    for (p in targetPages) {
                        val page = doc.getPage(p - 1)
                        page.rotation = ((page.rotation + op.degrees) % 360 + 360) % 360
                    }
                    doc.save(outFile)
                    PdfEditResult(
                        outFile,
                        "Rotated page(s) ${targetPages.joinToString(", ")} by ${op.degrees}°.",
                        newPageCount = doc.numberOfPages,
                    )
                }
            }

            is PdfEditOp.AddText -> {
                PDDocument.load(sourceFile).use { doc ->
                    val idx = (op.page - 1).coerceIn(0, doc.numberOfPages - 1)
                    val page = doc.getPage(idx)
                    val box = page.mediaBox
                    val fontSize = op.fontSize.coerceIn(8f, 48f)
                    val x = box.lowerLeftX + box.width * op.xPercent.coerceIn(0.02f, 0.90f)
                    val y = box.upperRightY - box.height * op.yPercent.coerceIn(0.04f, 0.96f)
                    if (PdfEditCommandParser.needsUnicodeRendering(op.text)) {
                        // Crisp HarfBuzz rendering via Android StaticLayout (supports Hindi Devanagari, ₹, etc.)
                        val maxW = ((box.upperRightX - x - 12f).coerceAtLeast(80f) * UNICODE_TEXT_RENDER_SCALE).toInt()
                        val bmp = renderUnicodeTextBitmap(op.text, fontSize, Color.BLACK, maxW)
                        try {
                            val pdImage = LosslessFactory.createFromImage(doc, bmp)
                            val drawW = bmp.width / UNICODE_TEXT_RENDER_SCALE
                            val drawH = bmp.height / UNICODE_TEXT_RENDER_SCALE
                            val drawY = (y - drawH + fontSize * 0.2f).coerceAtLeast(box.lowerLeftY + 4f)
                            PDPageContentStream(doc, page, PDPageContentStream.AppendMode.APPEND, true, true).use { cs ->
                                cs.drawImage(pdImage, x, drawY, drawW, drawH)
                            }
                        } finally {
                            bmp.recycle()
                        }
                    } else {
                        PDPageContentStream(doc, page, PDPageContentStream.AppendMode.APPEND, true, true).use { cs ->
                            cs.beginText()
                            cs.setNonStrokingColor(0f, 0f, 0f)
                            cs.setFont(PDType1Font.HELVETICA, fontSize)
                            cs.newLineAtOffset(x, y)
                            cs.showText(sanitizeForType1(op.text))
                            cs.endText()
                        }
                    }
                    doc.save(outFile)
                    PdfEditResult(outFile, "Added text on page ${idx + 1}.", newPageCount = doc.numberOfPages)
                }
            }

            is PdfEditOp.Highlight -> {
                PDDocument.load(sourceFile).use { doc ->
                    val idx = (op.page - 1).coerceIn(0, doc.numberOfPages - 1)
                    val page = doc.getPage(idx)
                    val box = page.mediaBox
                    val rx = box.lowerLeftX + box.width * op.xPercent.coerceIn(0f, 0.95f)
                    val rw = box.width * op.widthPercent.coerceIn(0.05f, 1f)
                    val rh = box.height * op.heightPercent.coerceIn(0.02f, 0.95f)
                    val ry = box.upperRightY - box.height * op.yPercent.coerceIn(0f, 0.95f) - rh
                    PDPageContentStream(doc, page, PDPageContentStream.AppendMode.APPEND, true, true).use { cs ->
                        val gs = PDExtendedGraphicsState().apply { nonStrokingAlphaConstant = 0.35f }
                        cs.setGraphicsStateParameters(gs)
                        cs.setNonStrokingColor(1f, 0.92f, 0.23f) // Yellow highlight
                        cs.addRect(rx, ry, rw, rh)
                        cs.fill()
                    }
                    doc.save(outFile)
                    PdfEditResult(outFile, "Added highlight on page ${idx + 1}.", newPageCount = doc.numberOfPages)
                }
            }

            is PdfEditOp.FillForm -> {
                PDDocument.load(sourceFile).use { doc ->
                    val form = doc.documentCatalog.acroForm
                        ?: error("This PDF has no fillable AcroForm fields.")
                    var updated = 0
                    for ((name, value) in op.fields) {
                        val field = form.getField(name) ?: continue
                        if (!field.isReadOnly) {
                            field.setValue(value)
                            updated++
                        }
                    }
                    form.needAppearances = true
                    doc.save(outFile)
                    PdfEditResult(outFile, "Filled $updated form field(s).", newPageCount = doc.numberOfPages)
                }
            }

            is PdfEditOp.InsertSignature -> {
                val bmp = requireNotNull(signatureBitmap) { "Pick a signature image first." }
                PDDocument.load(sourceFile).use { doc ->
                    val idx = (op.page - 1).coerceIn(0, doc.numberOfPages - 1)
                    val page = doc.getPage(idx)
                    val box = page.mediaBox
                    val pdImage = LosslessFactory.createFromImage(doc, bmp)
                    val drawW = box.width * op.widthPercent.coerceIn(0.10f, 0.60f)
                    val aspect = bmp.height.toFloat() / bmp.width.coerceAtLeast(1).toFloat()
                    val drawH = drawW * aspect
                    val x = box.lowerLeftX + box.width * op.xPercent.coerceIn(0.02f, 0.90f)
                    val y = (box.upperRightY - box.height * op.yPercent.coerceIn(0.05f, 0.95f) - drawH)
                        .coerceAtLeast(box.lowerLeftY + 8f)
                    PDPageContentStream(doc, page, PDPageContentStream.AppendMode.APPEND, true, true).use { cs ->
                        cs.drawImage(pdImage, x, y, drawW, drawH)
                    }
                    doc.save(outFile)
                    PdfEditResult(outFile, "Inserted signature image on page ${idx + 1}.", newPageCount = doc.numberOfPages)
                }
            }

            is PdfEditOp.ReplaceTextSimple -> {
                val (rawReplaced, visualReplaced, pageCount) = PDDocument.load(sourceFile).use { doc ->
                    val idx = (op.page - 1).coerceIn(0, doc.numberOfPages - 1)
                    val page = doc.getPage(idx)
                    // 1) Try plain literal Tj / TJ stream replacement first (best when uncompressed/simple font).
                    val streams = page.contentStreams
                    val combined = ByteArrayOutputStream()
                    while (streams.hasNext()) {
                        streams.next().createInputStream().use { s -> s.copyTo(combined) }
                        combined.write('\n'.code)
                    }
                    val rawText = combined.toString(Charsets.ISO_8859_1.name())
                    val hasUnicode = PdfEditCommandParser.needsUnicodeRendering(op.findText) ||
                        PdfEditCommandParser.needsUnicodeRendering(op.replaceText)
                    val (updated, literalCount) = if (!hasUnicode) {
                        PdfEditCommandParser.replaceLiteralPdfText(rawText, op.findText, op.replaceText)
                    } else {
                        rawText to 0
                    }
                    if (literalCount > 0) {
                        val rawStream = doc.document.createCOSStream()
                        rawStream.createOutputStream().use { out ->
                            out.write(updated.toByteArray(Charsets.ISO_8859_1))
                        }
                        page.cosObject.setItem(com.tom_roush.pdfbox.cos.COSName.CONTENTS, rawStream)
                        doc.save(outFile)
                        Triple(literalCount, 0, doc.numberOfPages)
                    } else {
                        // 2) Fallback for compressed/subsetted/CID fonts (Google Docs, Word, Canva, resumes):
                        // locate exact text bounding boxes via PDFTextStripper, sample background color from
                        // PdfRenderer, paint over the old box, and draw the replacement text in matching size.
                        val matches = locateTextBoxes(doc, idx + 1, op.findText)
                        if (matches.isEmpty()) {
                            doc.save(outFile)
                            Triple(0, 0, doc.numberOfPages)
                        } else {
                            val pageBmp = renderPageForSampling(sourceFile, idx)
                            val box = page.mediaBox
                            PDPageContentStream(doc, page, PDPageContentStream.AppendMode.APPEND, true, true).use { cs ->
                                for (m in matches) {
                                    // Convert PDFTextStripper top-down coords to PDF bottom-up coords.
                                    val padX = 1.5f
                                    val padY = 2.0f
                                    val pdfX = m.x - padX
                                    val pdfW = (m.width + padX * 2f).coerceAtLeast(8f)
                                    val pdfH = (m.height + padY * 2f).coerceAtLeast(m.fontSize * 1.15f)
                                    val pdfY = box.upperRightY - m.yTop - m.height - padY

                                    // Sample background & text color from rendered page pixels.
                                    val bgColor = if (pageBmp != null) {
                                        sampleBackgroundColor(pageBmp, box.width, box.height, m.x - 3f, m.yTop + m.height * 0.5f)
                                    } else {
                                        Color.WHITE
                                    }
                                    val br = Color.red(bgColor) / 255f
                                    val bg = Color.green(bgColor) / 255f
                                    val bb = Color.blue(bgColor) / 255f
                                    cs.setNonStrokingColor(br, bg, bb)
                                    cs.addRect(pdfX, pdfY, pdfW, pdfH)
                                    cs.fill()

                                    // Choose crisp contrasting ink color (white on dark bg, black on light bg).
                                    val lum = 0.299f * br + 0.587f * bg + 0.114f * bb
                                    val inkColor = if (lum < 0.45f) Color.WHITE else Color.rgb(15, 15, 15)
                                    val fontSize = m.fontSize.coerceIn(7f, 48f)
                                    if (PdfEditCommandParser.needsUnicodeRendering(op.replaceText)) {
                                        val maxW = ((box.upperRightX - m.x - 6f).coerceAtLeast(80f) * UNICODE_TEXT_RENDER_SCALE).toInt()
                                        val bmp = renderUnicodeTextBitmap(op.replaceText, fontSize, inkColor, maxW)
                                        try {
                                            val pdImage = LosslessFactory.createFromImage(doc, bmp)
                                            val drawW = bmp.width / UNICODE_TEXT_RENDER_SCALE
                                            val drawH = bmp.height / UNICODE_TEXT_RENDER_SCALE
                                            cs.drawImage(pdImage, m.x, box.upperRightY - m.yTop - m.height - 1f, drawW, drawH)
                                        } finally {
                                            bmp.recycle()
                                        }
                                    } else {
                                        if (lum < 0.45f) {
                                            cs.setNonStrokingColor(1f, 1f, 1f)
                                        } else {
                                            cs.setNonStrokingColor(0.06f, 0.06f, 0.06f)
                                        }
                                        cs.beginText()
                                        cs.setFont(PDType1Font.HELVETICA, fontSize)
                                        cs.newLineAtOffset(m.x, box.upperRightY - m.yTop - m.height + fontSize * 0.12f)
                                        cs.showText(sanitizeForType1(op.replaceText))
                                        cs.endText()
                                    }
                                }
                            }
                            pageBmp?.recycle()
                            doc.save(outFile)
                            Triple(0, matches.size, doc.numberOfPages)
                        }
                    }
                }
                Log.i("Sarthi", "PDF replace page=${op.page} literal=$rawReplaced visual=$visualReplaced")
                when {
                    rawReplaced > 0 -> PdfEditResult(
                        outputFile = outFile,
                        message = "Replaced $rawReplaced text match(es) on page ${op.page}.",
                        warning = "Vector replacement applied. Check the preview — spacing/kerning can shift in some PDFs.",
                        newPageCount = pageCount,
                    )
                    visualReplaced > 0 -> PdfEditResult(
                        outputFile = outFile,
                        message = "Visually replaced $visualReplaced match(es) on page ${op.page} (matched font size & background).",
                        warning = "Visual overlay used because this PDF uses subsetted/CID fonts. Underlying old text still exists inside the PDF stream — for sensitive data, use Redact instead.",
                        newPageCount = pageCount,
                    )
                    else -> PdfEditResult(
                        outputFile = outFile,
                        message = "Could not find \"${op.findText}\" on page ${op.page}.",
                        warning = "Make sure you're on the right page and the text matches what's shown (scanned/image-only PDFs have no selectable text; use Redact + Add text).",
                        newPageCount = pageCount,
                    )
                }
            }

            is PdfEditOp.RedactRegion -> {
                // TRUE REDACTION: rasterize the target page to bitmap pixels, paint opaque black
                // over the redacted rectangle, and replace the page with ONLY the flattened image
                // (zero underlying text stream, annotations, or form fields remain on that page).
                // Also strip document metadata.
                val pageCount = inspectFile(context, sourceFile).pageCount
                val idx = (op.page - 1).coerceIn(0, pageCount - 1)
                val redactedBmp = renderRedactedPageBitmap(sourceFile, idx, op)
                    ?: error("Could not rasterize page ${idx + 1} for true redaction.")
                try {
                    PDDocument.load(sourceFile).use { doc ->
                        val origPage = doc.getPage(idx)
                        val box = PDRectangle(origPage.mediaBox.width, origPage.mediaBox.height)
                        val newPage = PDPage(box)
                        val jpeg = JPEGFactory.createFromImage(doc, redactedBmp, 0.92f)
                        PDPageContentStream(doc, newPage).use { cs ->
                            cs.drawImage(jpeg, 0f, 0f, box.width, box.height)
                        }
                        doc.pages.insertAfter(newPage, origPage)
                        doc.removePage(origPage)
                        // Strip metadata so author/title/subject/keywords don't leak.
                        doc.documentInformation = PDDocumentInformation()
                        doc.save(outFile)
                        PdfEditResult(
                            outputFile = outFile,
                            message = "Permanently redacted region on page ${idx + 1} (flattened pixels; underlying text, annotations & metadata removed).",
                            newPageCount = doc.numberOfPages,
                        )
                    }
                } finally {
                    redactedBmp.recycle()
                }
            }
        }
    }

    private fun renderRedactedPageBitmap(
        sourceFile: File,
        pageIndex: Int,
        op: PdfEditOp.RedactRegion,
    ): Bitmap? {
        return runCatching {
            ParcelFileDescriptor.open(sourceFile, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                PdfRenderer(pfd).use { renderer ->
                    renderer.openPage(pageIndex).use { page ->
                        val scale = 2.0f
                        val w = (page.width * scale).toInt().coerceIn(400, 2200)
                        val h = (page.height * scale).toInt().coerceIn(400, 3200)
                        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                        val canvas = Canvas(bmp)
                        canvas.drawColor(Color.WHITE)
                        page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        val left = w * op.xPercent.coerceIn(0f, 0.98f)
                        val top = h * op.yPercent.coerceIn(0f, 0.98f)
                        val right = (left + w * op.widthPercent.coerceIn(0.02f, 1f)).coerceAtMost(w.toFloat())
                        val bottom = (top + h * op.heightPercent.coerceIn(0.02f, 1f)).coerceAtMost(h.toFloat())
                        val paint = Paint().apply {
                            color = Color.BLACK
                            style = Paint.Style.FILL
                        }
                        canvas.drawRect(left, top, right, bottom, paint)
                        bmp
                    }
                }
            }
        }.getOrNull()
    }

    /**
     * Renders a single page as base64 JPEG (for explicit-consent AI rebuild requests).
     */
    suspend fun renderPageAsBase64Jpeg(
        file: File,
        pageIndex: Int,
        maxWidthPx: Int = 1100,
    ): String? = withContext(Dispatchers.IO) {
        val bmp = renderPreviewPage(file, pageIndex, maxWidthPx) ?: return@withContext null
        try {
            val out = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.JPEG, 78, out)
            android.util.Base64.encodeToString(out.toByteArray(), android.util.Base64.NO_WRAP)
        } finally {
            bmp.recycle()
        }
    }

    /**
     * Replaces one page in [originalFile] with the page(s) from [rebuiltPagePdf], keeping
     * all other original pages 100% untouched. Writes to a brand-new temp copy.
     */
    suspend fun replaceSinglePageWithPdf(
        context: Context,
        originalFile: File,
        pageIndexZeroBased: Int,
        rebuiltPagePdf: File,
    ): PdfEditResult = withContext(Dispatchers.IO) {
        ensureInitialized(context)
        val outFile = File(tempDir(context), "rebuilt_${System.currentTimeMillis()}.pdf")
        PDDocument.load(originalFile).use { origDoc ->
            PDDocument.load(rebuiltPagePdf).use { rebuiltDoc ->
                require(rebuiltDoc.numberOfPages > 0) { "Rebuilt PDF contains no pages." }
                val safeIdx = pageIndexZeroBased.coerceIn(0, origDoc.numberOfPages - 1)
                val targetPage = origDoc.getPage(safeIdx)
                var anchor = targetPage
                for (i in 0 until rebuiltDoc.numberOfPages) {
                    val imported = origDoc.importPage(rebuiltDoc.getPage(i))
                    origDoc.pages.insertAfter(imported, anchor)
                    anchor = imported
                }
                origDoc.removePage(targetPage)
                origDoc.save(outFile)
                PdfEditResult(
                    outputFile = outFile,
                    message = "Rebuilt page ${safeIdx + 1} with AI (${rebuiltDoc.numberOfPages} page(s) generated; other pages untouched).",
                    warning = "Review the preview carefully — logos, stamps, or exact proprietary fonts from the original may not appear identically. You can insert your signature image via Manual tools.",
                    newPageCount = origDoc.numberOfPages,
                )
            }
        }
    }

    suspend fun renderPreviewPage(
        file: File,
        pageIndex: Int,
        maxWidthPx: Int = 960,
    ): Bitmap? = withContext(Dispatchers.IO) {
        runCatching {
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                PdfRenderer(pfd).use { renderer ->
                    if (renderer.pageCount <= 0) return@use null
                    val safeIdx = pageIndex.coerceIn(0, renderer.pageCount - 1)
                    renderer.openPage(safeIdx).use { page ->
                        val scale = (maxWidthPx.toFloat() / page.width.coerceAtLeast(1)).coerceIn(0.5f, 2.5f)
                        val w = (page.width * scale).toInt().coerceAtLeast(1)
                        val h = (page.height * scale).toInt().coerceAtLeast(1)
                        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                        Canvas(bmp).drawColor(Color.WHITE)
                        page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        bmp
                    }
                }
            }
        }.getOrNull()
    }

    suspend fun saveCopyToUri(context: Context, sourceTempFile: File, destUri: Uri): Boolean =
        withContext(Dispatchers.IO) {
            runCatching {
                context.contentResolver.openOutputStream(destUri)?.use { out ->
                    sourceTempFile.inputStream().use { inp -> inp.copyTo(out) }
                } ?: return@runCatching false
                true
            }.getOrDefault(false)
        }

    suspend fun saveCopyToDownloads(context: Context, sourceTempFile: File, suggestedName: String): String? =
        withContext(Dispatchers.IO) {
            val safeName = suggestedName.ifBlank { "edited_${System.currentTimeMillis()}.pdf" }
                .let { if (it.endsWith(".pdf", ignoreCase = true)) it else "$it.pdf" }
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, safeName)
                put(MediaStore.Downloads.MIME_TYPE, "application/pdf")
                put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/NexTera")
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return@withContext null
            runCatching {
                resolver.openOutputStream(uri)?.use { out ->
                    sourceTempFile.inputStream().use { inp -> inp.copyTo(out) }
                } ?: error("Output stream unavailable")
                "Downloads/NexTera/$safeName"
            }.getOrNull()
        }

    private data class LocatedTextBox(
        val x: Float,
        val yTop: Float,
        val width: Float,
        val height: Float,
        val fontSize: Float,
    )

    private fun locateTextBoxes(
        doc: PDDocument,
        pageOneBased: Int,
        needle: String,
    ): List<LocatedTextBox> {
        val cleanNeedle = needle.trim().replace(Regex("""\s+"""), " ")
        if (cleanNeedle.isEmpty()) return emptyList()
        val lowerNeedle = cleanNeedle.lowercase(java.util.Locale.ROOT)
        val allPositions = mutableListOf<TextPosition>()

        // Collect EVERY glyph on the page (handles dates/phrases split across multiple writeString calls!).
        val stripper = object : PDFTextStripper() {
            override fun processTextPosition(text: TextPosition?) {
                if (text != null) allPositions.add(text)
            }
        }
        stripper.startPage = pageOneBased
        stripper.endPage = pageOneBased
        runCatching { stripper.getText(doc) }
        if (allPositions.isEmpty()) return emptyList()

        // Group glyphs into visual lines (by similar yDirAdj) and sort left-to-right.
        val lines = mutableListOf<MutableList<TextPosition>>()
        for (tp in allPositions.sortedWith(compareBy({ it.yDirAdj }, { it.xDirAdj }))) {
            val tol = (tp.heightDir.coerceAtLeast(6f)) * 0.55f
            val matchLine = lines.lastOrNull { line ->
                kotlin.math.abs(line.first().yDirAdj - tp.yDirAdj) <= tol
            }
            if (matchLine != null) {
                matchLine.add(tp)
            } else {
                lines.add(mutableListOf(tp))
            }
        }

        val found = mutableListOf<LocatedTextBox>()
        for (rawLine in lines) {
            val line = rawLine.sortedBy { it.xDirAdj }
            val lineChars = StringBuilder()
            val charToTpIdx = mutableListOf<Int>()
            for (i in line.indices) {
                val tp = line[i]
                if (i > 0) {
                    val prev = line[i - 1]
                    val gap = tp.xDirAdj - (prev.xDirAdj + prev.widthDirAdj)
                    val spaceThreshold = (prev.widthOfSpace.takeIf { it > 0.5f } ?: (prev.fontSizeInPt * 0.25f)).coerceAtLeast(1.5f) * 0.45f
                    if (gap > spaceThreshold && (lineChars.isEmpty() || lineChars.last() != ' ')) {
                        lineChars.append(' ')
                        charToTpIdx.add(i)
                    }
                }
                val u = tp.unicode.orEmpty()
                lineChars.append(u)
                repeat(u.length) { charToTpIdx.add(i) }
            }
            val normalizedLine = lineChars.toString().lowercase(java.util.Locale.ROOT)
            var searchFrom = 0
            while (searchFrom < normalizedLine.length) {
                val idx = normalizedLine.indexOf(lowerNeedle, startIndex = searchFrom)
                if (idx < 0) break
                val lastCharIdx = (idx + lowerNeedle.length - 1).coerceAtMost(charToTpIdx.lastIndex)
                val startTpIdx = charToTpIdx.getOrElse(idx) { 0 }.coerceIn(0, line.lastIndex)
                val endTpIdx = charToTpIdx.getOrElse(lastCharIdx) { line.lastIndex }.coerceIn(startTpIdx, line.lastIndex)
                val startTp = line[startTpIdx]
                val endTp = line[endTpIdx]
                val x = startTp.xDirAdj
                val maxH = (startTpIdx..endTpIdx).maxOfOrNull { k -> line[k].heightDir } ?: startTp.heightDir
                val baseY = (startTpIdx..endTpIdx).maxOfOrNull { k -> line[k].yDirAdj } ?: startTp.yDirAdj
                val yTop = baseY - maxH
                val w = ((endTp.xDirAdj + endTp.widthDirAdj) - x).coerceAtLeast(startTp.widthDirAdj)
                val fontSize = startTp.fontSizeInPt.takeIf { it > 1f } ?: maxH.coerceAtLeast(9f)
                found.add(
                    LocatedTextBox(
                        x = x,
                        yTop = yTop,
                        width = w,
                        height = maxH.coerceAtLeast(fontSize * 0.9f),
                        fontSize = fontSize,
                    ),
                )
                searchFrom = idx + lowerNeedle.length
            }
        }
        return found
    }

    private fun renderPageForSampling(sourceFile: File, pageIndex: Int): Bitmap? = runCatching {
        ParcelFileDescriptor.open(sourceFile, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
            PdfRenderer(pfd).use { renderer ->
                renderer.openPage(pageIndex).use { page ->
                    val bmp = Bitmap.createBitmap(page.width.coerceAtLeast(1), page.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
                    Canvas(bmp).drawColor(Color.WHITE)
                    page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    bmp
                }
            }
        }
    }.getOrNull()

    private fun sampleBackgroundColor(
        bmp: Bitmap,
        pdfW: Float,
        pdfH: Float,
        pdfX: Float,
        pdfYTop: Float,
    ): Int {
        val px = ((pdfX / pdfW.coerceAtLeast(1f)) * bmp.width).toInt().coerceIn(0, bmp.width - 1)
        val py = ((pdfYTop / pdfH.coerceAtLeast(1f)) * bmp.height).toInt().coerceIn(0, bmp.height - 1)
        return bmp.getPixel(px, py)
    }

    /**
     * Renders Hindi / Devanagari / ₹ / arbitrary Unicode text to a transparent ARGB Bitmap
     * using Android's StaticLayout + HarfBuzz text shaping so conjuncts render accurately.
     */
    private fun renderUnicodeTextBitmap(
        text: String,
        fontSizePt: Float,
        textColor: Int,
        maxWidthPx: Int,
    ): Bitmap {
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = textColor
            textSize = fontSizePt * UNICODE_TEXT_RENDER_SCALE
            typeface = Typeface.SANS_SERIF
        }
        val safeMaxW = maxWidthPx.coerceAtLeast(64)
        val layout = StaticLayout.Builder
            .obtain(text, 0, text.length, paint, safeMaxW)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setIncludePad(true)
            .build()
        val measuredMaxLine = (0 until layout.lineCount)
            .maxOfOrNull { layout.getLineWidth(it) }
            ?: safeMaxW.toFloat()
        val bmpW = kotlin.math.ceil(measuredMaxLine + 8f).toInt().coerceIn(8, safeMaxW + 8)
        val bmpH = layout.height.coerceAtLeast(8)
        val bmp = Bitmap.createBitmap(bmpW, bmpH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        layout.draw(canvas)
        return bmp
    }

    /** Standard Type1 Helvetica supports ASCII/WinAnsi; normalize smart punctuation before falling back. */
    private fun sanitizeForType1(input: String): String = input
        .replace('’', '\'')
        .replace('‘', '\'')
        .replace('“', '"')
        .replace('”', '"')
        .replace('–', '-')
        .replace('—', '-')
        .map { ch -> if (ch.code in 32..126 || ch.code in 160..255) ch else '?' }
        .joinToString("")

    private const val UNICODE_TEXT_RENDER_SCALE = 3.0f
}
