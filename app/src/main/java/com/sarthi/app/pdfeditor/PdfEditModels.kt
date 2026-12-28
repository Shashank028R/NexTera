package com.sarthi.app.pdfeditor

import java.io.File

data class PdfFormFieldInfo(
    val name: String,
    val currentValue: String,
    val isReadOnly: Boolean = false,
)

data class PdfDocInfo(
    val pageCount: Int,
    val formFields: List<PdfFormFieldInfo> = emptyList(),
    val hasMetadata: Boolean = false,
)

sealed class PdfEditOp {
    data class Merge(val label: String = "Merge PDFs") : PdfEditOp()
    data class Split(val pages: List<Int>) : PdfEditOp()
    data class DeletePages(val pages: List<Int>) : PdfEditOp()
    data class ReorderPages(val newOrder: List<Int>) : PdfEditOp()
    data class RotatePages(val pages: List<Int>, val degrees: Int) : PdfEditOp()
    data class AddText(
        val page: Int,
        val text: String,
        val xPercent: Float = 0.08f,
        val yPercent: Float = 0.10f,
        val fontSize: Float = 14f,
    ) : PdfEditOp()
    data class Highlight(
        val page: Int,
        val xPercent: Float = 0.08f,
        val yPercent: Float = 0.18f,
        val widthPercent: Float = 0.84f,
        val heightPercent: Float = 0.06f,
    ) : PdfEditOp()
    data class FillForm(val fields: Map<String, String>) : PdfEditOp()
    data class InsertSignature(
        val page: Int,
        val xPercent: Float = 0.60f,
        val yPercent: Float = 0.80f,
        val widthPercent: Float = 0.28f,
    ) : PdfEditOp()
    data class ReplaceTextSimple(
        val page: Int,
        val findText: String,
        val replaceText: String,
    ) : PdfEditOp()
    data class RedactRegion(
        val page: Int,
        val xPercent: Float = 0.08f,
        val yPercent: Float = 0.20f,
        val widthPercent: Float = 0.84f,
        val heightPercent: Float = 0.08f,
    ) : PdfEditOp()
}

data class PdfEditResult(
    val outputFile: File,
    val message: String,
    val warning: String? = null,
    val newPageCount: Int = 0,
)
