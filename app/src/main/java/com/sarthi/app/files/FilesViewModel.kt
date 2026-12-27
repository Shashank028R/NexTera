package com.sarthi.app.files

import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.sarthi.app.gemini.RequestCounter
import com.sarthi.app.providers.GeminiProviderClient
import com.sarthi.app.providers.JobRole
import com.sarthi.app.providers.KeyManagerStore
import com.sarthi.app.providers.OpenAiProviderClient
import com.sarthi.app.providers.ProviderRouter
import com.sarthi.app.providers.ProviderType
import com.sarthi.app.providers.UnifiedChatMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import java.util.UUID

data class FilesUiState(
    val hasAllFilesAccess: Boolean = false,
    val selectedFolderLabel: String? = null,
    val indexedCount: Int = 0,
    val searchQuery: String = "",
    val typeFilter: FileTypeFilter = FileTypeFilter.ALL,
    val dateFilter: DateFilter = DateFilter.ANY,
    val results: List<FileIndexEntry> = emptyList(),
    val questionInput: String = "",
    val pendingConsent: FileReadConsentRequest? = null,
    val isBusy: Boolean = false,
    val latestAnswer: FileAnswerResult? = null,
    val tempFileCount: Int = 0,
    val tempBytes: Long = 0L,
    val statusNotice: String? = null,
    val isError: Boolean = false,
)

class FilesViewModel(
    private val appContext: Context,
    private val tempStore: FileTempStore,
    private val keyManager: KeyManagerStore,
    private val router: ProviderRouter,
) : ViewModel() {

    private val fileIndex = LocalFileIndex()
    private val consentLedger = FileConsentLedger()

    private val _uiState = MutableStateFlow(
        FilesUiState(
            hasAllFilesAccess = Environment.isExternalStorageManager(),
            tempFileCount = tempStore.listTempFiles().size,
            tempBytes = tempStore.totalTempBytes(),
        ),
    )
    val uiState: StateFlow<FilesUiState> = _uiState.asStateFlow()

    fun refreshAccessAndIndex() {
        val allFiles = Environment.isExternalStorageManager()
        _uiState.update {
            it.copy(
                hasAllFilesAccess = allFiles,
                tempFileCount = tempStore.listTempFiles().size,
                tempBytes = tempStore.totalTempBytes(),
            )
        }
        if (allFiles && fileIndex.count() == 0) {
            indexAllFilesMetadataOnly()
        }
    }

    /**
     * Builds metadata-only index from Downloads/Documents/external root (zero file content reads).
     */
    fun indexAllFilesMetadataOnly() {
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true, statusNotice = "Indexing file names (no contents read)…", isError = false) }
            val items = withContext(Dispatchers.IO) {
                val roots = listOfNotNull(
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS),
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES),
                ).filter { it.exists() && it.isDirectory }
                val collected = mutableListOf<FileIndexEntry>()
                for (dir in roots) {
                    walkMetadataOnly(dir, depth = 0, out = collected, maxItems = 500)
                }
                collected
            }
            fileIndex.replaceAll(items)
            applySearchLocked("Indexed ${items.size} files (metadata only — zero contents read).")
        }
    }

    /**
     * Alternative permissionless folder-picker index via Storage Access Framework.
     */
    fun indexFolderTreeUri(treeUri: Uri) {
        PhoneFileHelper.saveFolderTreeUri(appContext, treeUri)
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true, statusNotice = "Indexing selected folder (metadata only)…", isError = false) }
            val items = withContext(Dispatchers.IO) {
                val out = mutableListOf<FileIndexEntry>()
                val rootDocId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull()
                    ?: return@withContext emptyList()
                walkTreeMetadataOnly(treeUri, rootDocId, depth = 0, out = out, maxItems = 300)
                out
            }
            fileIndex.replaceAll(items)
            val label = treeUri.lastPathSegment?.substringAfterLast(':')?.ifBlank { "Selected folder" } ?: "Selected folder"
            _uiState.update { it.copy(selectedFolderLabel = label) }
            applySearchLocked("Indexed ${items.size} files from $label (metadata only).")
        }
    }

    fun onSearchQueryChanged(query: String) {
        _uiState.update { it.copy(searchQuery = query) }
        applySearchLocked()
    }

    fun onTypeFilterChanged(filter: FileTypeFilter) {
        _uiState.update { it.copy(typeFilter = filter) }
        applySearchLocked()
    }

    fun onDateFilterChanged(filter: DateFilter) {
        _uiState.update { it.copy(dateFilter = filter) }
        applySearchLocked()
    }

    fun onQuestionChanged(question: String) {
        _uiState.update { it.copy(questionInput = question) }
    }

    /**
     * Opens mandatory per-file, per-task tap-Allow consent card BEFORE reading any bytes.
     */
    fun requestReadFile(file: FileIndexEntry) {
        val question = _uiState.value.questionInput.trim().ifEmpty { "Summarize this file briefly." }
        val cfg = keyManager.loadJobModelConfig()
        val provider = if (cfg.chatModel.startsWith("gpt-")) ProviderType.OPENAI else ProviderType.GEMINI
        val targetLabel = "${provider.displayName} (${cfg.chatModel})"
        val taskId = UUID.randomUUID().toString()
        _uiState.update {
            it.copy(
                pendingConsent = FileReadConsentRequest(
                    taskId = taskId,
                    file = file,
                    targetProviderName = targetLabel,
                    question = question,
                ),
            )
        }
    }

    fun denyPendingRead() {
        val req = _uiState.value.pendingConsent ?: return
        consentLedger.revokeTask(req.taskId)
        _uiState.update {
            it.copy(
                pendingConsent = null,
                statusNotice = "Denied: ${req.file.displayName} was NOT read or sent.",
                isError = false,
            )
        }
    }

    fun allowPendingRead() {
        val req = _uiState.value.pendingConsent ?: return
        consentLedger.grant(req.taskId, req.file.id)
        _uiState.update { it.copy(pendingConsent = null, isBusy = true, statusNotice = "Extracting locally…", isError = false) }
        viewModelScope.launch {
            try {
                if (!consentLedger.isGranted(req.taskId, req.file.id)) return@launch
                val extracted = withContext(Dispatchers.IO) {
                    val stream = if (req.file.isContentUri) {
                        appContext.contentResolver.openInputStream(Uri.parse(req.file.pathOrUri))
                    } else {
                        val f = File(req.file.pathOrUri)
                        if (f.exists() && f.canRead()) f.inputStream() else null
                    }
                    if (stream == null) {
                        ExtractedFileResult(req.file.displayName, req.file.sizeBytes, emptyList(), "Could not open file.")
                    } else {
                        stream.use { LocalFileExtractor.extract(req.file.displayName, req.file.extension, req.file.sizeBytes, it) }
                    }
                }

                if (extracted.pages.isEmpty()) {
                    _uiState.update {
                        it.copy(
                            isBusy = false,
                            statusNotice = extracted.note ?: "No readable text extracted from ${req.file.displayName}.",
                            isError = true,
                        )
                    }
                    return@launch
                }

                val snippets = LocalFileExtractor.selectRelevantSnippets(extracted, req.question)
                // Write extracted text strictly to app-private temp dir during the task.
                withContext(Dispatchers.IO) {
                    tempStore.writeExtractedTemp(
                        taskId = req.taskId,
                        fileId = req.file.id,
                        content = snippets.joinToString("\n\n") { "[Page ${it.pageNumber}]\n${it.text}" },
                    )
                }

                val (sysPrompt, userPrompt) = LocalFileExtractor.buildUntrustedDataPrompt(req.question, snippets)
                RequestCounter.recordRequest()
                val routed = router.route(
                    job = JobRole.CHAT,
                    systemPrompt = sysPrompt,
                    messages = listOf(UnifiedChatMessage(role = "user", text = userPrompt)),
                    confirmPaidSwitch = { _, _, _ -> false }, // Never silently switch to paid provider on file reads!
                )

                val citations = snippets.map { "${it.fileName} | Page ${it.pageNumber}" }.distinct()
                val answer = routed.success?.text
                val clearedCount = withContext(Dispatchers.IO) { tempStore.clearForTask(req.taskId) }
                consentLedger.revokeTask(req.taskId)

                _uiState.update {
                    it.copy(
                        isBusy = false,
                        tempFileCount = tempStore.listTempFiles().size,
                        tempBytes = tempStore.totalTempBytes(),
                        latestAnswer = if (answer != null) {
                            FileAnswerResult(
                                fileName = req.file.displayName,
                                providerUsed = routed.activeNotice,
                                answer = answer,
                                citations = citations,
                                tempCleared = clearedCount >= 0,
                            )
                        } else {
                            it.latestAnswer
                        },
                        statusNotice = if (answer != null) {
                            "Answered from ${req.file.displayName} • temp files cleared automatically."
                        } else {
                            routed.exhaustedReason ?: "Failed to query AI provider."
                        },
                        isError = answer == null,
                    )
                }
            } finally {
                // Guarantee cleanup even on cancellation or error.
                withContext(Dispatchers.IO) { tempStore.clearForTask(req.taskId) }
                consentLedger.revokeTask(req.taskId)
                _uiState.update {
                    it.copy(
                        tempFileCount = tempStore.listTempFiles().size,
                        tempBytes = tempStore.totalTempBytes(),
                    )
                }
            }
        }
    }

    fun clearAllTempNow() {
        val removed = tempStore.clearAll()
        consentLedger.clearAll()
        _uiState.update {
            it.copy(
                tempFileCount = tempStore.listTempFiles().size,
                tempBytes = tempStore.totalTempBytes(),
                statusNotice = "Cleared $removed temporary file(s). Original files untouched.",
                isError = false,
            )
        }
    }

    private fun applySearchLocked(notice: String? = null) {
        val st = _uiState.value
        val results = fileIndex.search(
            FileSearchQuery(
                nameContains = st.searchQuery,
                typeFilter = st.typeFilter,
                dateFilter = st.dateFilter,
            ),
        )
        _uiState.update {
            it.copy(
                isBusy = false,
                indexedCount = fileIndex.count(),
                results = results,
                statusNotice = notice ?: it.statusNotice,
            )
        }
    }

    private fun walkMetadataOnly(
        dir: File,
        depth: Int,
        out: MutableList<FileIndexEntry>,
        maxItems: Int,
    ) {
        if (depth > 4 || out.size >= maxItems) return
        val children = dir.listFiles() ?: return
        for (f in children) {
            if (out.size >= maxItems) break
            if (f.name.startsWith(".")) continue
            if (f.isDirectory) {
                walkMetadataOnly(f, depth + 1, out, maxItems)
            } else if (f.isFile) {
                val ext = f.extension.lowercase(Locale.ROOT)
                out.add(
                    FileIndexEntry(
                        id = f.absolutePath.hashCode().toString(),
                        displayName = f.name,
                        extension = ext,
                        sizeBytes = f.length(),
                        lastModifiedMs = f.lastModified(),
                        pathOrUri = f.absolutePath,
                        isContentUri = false,
                    ),
                )
            }
        }
    }

    private fun walkTreeMetadataOnly(
        treeUri: Uri,
        parentDocId: String,
        depth: Int,
        out: MutableList<FileIndexEntry>,
        maxItems: Int,
    ) {
        if (depth > 3 || out.size >= maxItems) return
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
        )
        runCatching {
            appContext.contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                while (cursor.moveToNext() && out.size < maxItems) {
                    val docId = cursor.getString(0) ?: continue
                    val name = cursor.getString(1) ?: continue
                    val mime = cursor.getString(2).orEmpty()
                    val size = cursor.getLong(3)
                    val modified = cursor.getLong(4)
                    if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                        walkTreeMetadataOnly(treeUri, docId, depth + 1, out, maxItems)
                    } else {
                        val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                        val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
                        out.add(
                            FileIndexEntry(
                                id = docUri.toString().hashCode().toString(),
                                displayName = name,
                                extension = ext,
                                sizeBytes = size,
                                lastModifiedMs = modified,
                                pathOrUri = docUri.toString(),
                                isContentUri = true,
                            ),
                        )
                    }
                }
            }
        }
    }

    class Factory(private val appContext: Context) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            val km = KeyManagerStore.create(appContext)
            val router = ProviderRouter(
                keyManager = km,
                clients = mapOf(
                    ProviderType.GEMINI to GeminiProviderClient(),
                    ProviderType.OPENAI to OpenAiProviderClient(),
                ),
            )
            return FilesViewModel(
                appContext = appContext,
                tempStore = FileTempStore.create(appContext.filesDir),
                keyManager = km,
                router = router,
            ) as T
        }
    }
}
