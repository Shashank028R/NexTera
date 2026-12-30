package com.sarthi.app.pdfeditor

import android.graphics.Bitmap
import androidx.lifecycle.ViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.File

enum class PdfEditorMode {
    EDIT,
    CREATE,
}

data class PdfEditorUiState(
    val mode: PdfEditorMode = PdfEditorMode.EDIT,
    val originalName: String? = null,
    val workingFile: File? = null,
    val historyStack: List<File> = emptyList(),
    val extraMergeFiles: List<Pair<String, File>> = emptyList(),
    val signatureBitmap: Bitmap? = null,
    val docInfo: PdfDocInfo? = null,
    val previewBitmap: Bitmap? = null,
    val currentPageIdx: Int = 0,
    val createPrompt: String = "",
    val commandText: String = "",
    val lastCreatedHtml: String? = null,
    val isBusy: Boolean = false,
    val statusNotice: String? = null,
    val warningNotice: String? = null,
)

/**
 * Survives tab switches and screen rotation so opened/created PDFs, previews, undo stack,
 * form/signature drafts, and create prompts are never lost while navigating NexTera.
 */
class PdfEditorViewModel : ViewModel() {
    private val _uiState = MutableStateFlow(PdfEditorUiState())
    val uiState: StateFlow<PdfEditorUiState> = _uiState.asStateFlow()

    fun update(transform: (PdfEditorUiState) -> PdfEditorUiState) {
        _uiState.update(transform)
    }

    fun setMode(mode: PdfEditorMode) {
        _uiState.update { it.copy(mode = mode, statusNotice = null, warningNotice = null) }
    }

    fun setCreatePrompt(text: String) {
        _uiState.update { it.copy(createPrompt = text) }
    }

    fun setCommandText(text: String) {
        _uiState.update { it.copy(commandText = text) }
    }

    fun setCurrentPage(pageIdx: Int) {
        _uiState.update { it.copy(currentPageIdx = pageIdx) }
    }

    fun startNewDocument() {
        _uiState.update {
            it.copy(
                mode = PdfEditorMode.CREATE,
                originalName = null,
                workingFile = null,
                historyStack = emptyList(),
                extraMergeFiles = emptyList(),
                docInfo = null,
                previewBitmap = null,
                currentPageIdx = 0,
                lastCreatedHtml = null,
                statusNotice = null,
                warningNotice = null,
            )
        }
    }
}
