package com.sarthi.app.files

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import com.sarthi.app.gemini.RequestCounter
import com.sarthi.app.providers.GeminiProviderClient
import com.sarthi.app.providers.JobRole
import com.sarthi.app.providers.KeyManagerStore
import com.sarthi.app.providers.OpenAiProviderClient
import com.sarthi.app.providers.ProviderRouter
import com.sarthi.app.providers.ProviderType
import com.sarthi.app.providers.UnifiedChatMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import java.util.UUID

/**
 * Shared local file index, SAF folder persistence, and consent-gated summarizer
 * used by both FilesScreen and Gemini Live Voice (`find_files` / `read_file_summary`).
 *
 * - Metadata search reads ZERO file contents.
 * - Never modifies or deletes original user files.
 * - All extracted text stays in app-private temp storage and is wiped immediately in `finally`.
 */
object PhoneFileHelper {

    private const val PREFS_NAME = "nextera_files_prefs"
    private const val KEY_SAVED_TREE_URI = "saved_folder_tree_uri"

    @Volatile
    private var cachedEntries: List<FileIndexEntry> = emptyList()

    private val localIndex = LocalFileIndex()

    fun saveFolderTreeUri(context: Context, uri: Uri) {
        runCatching {
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION
            context.contentResolver.takePersistableUriPermission(uri, flags)
        }
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_SAVED_TREE_URI, uri.toString())
            .apply()
    }

    fun getSavedFolderTreeUri(context: Context): Uri? {
        val raw = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_SAVED_TREE_URI, null)
            ?.takeIf { it.isNotBlank() }
            ?: return null
        return runCatching { Uri.parse(raw) }.getOrNull()
    }

    fun hasAnyFileAccess(context: Context): Boolean =
        Environment.isExternalStorageManager() || getSavedFolderTreeUri(context) != null

    suspend fun refreshIndexMetadataOnly(context: Context): List<FileIndexEntry> = withContext(Dispatchers.IO) {
        val collected = mutableListOf<FileIndexEntry>()
        if (Environment.isExternalStorageManager()) {
            val roots = listOfNotNull(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS),
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES),
            ).filter { it.exists() && it.isDirectory }
            for (dir in roots) {
                walkMetadataOnly(dir, depth = 0, out = collected, maxItems = 600)
            }
        }
        val savedTree = getSavedFolderTreeUri(context)
        if (savedTree != null) {
            val rootDocId = runCatching { DocumentsContract.getTreeDocumentId(savedTree) }.getOrNull()
            if (rootDocId != null) {
                walkTreeMetadataOnly(context, savedTree, rootDocId, depth = 0, out = collected, maxItems = 400)
            }
        }
        val deduped = collected.distinctBy { it.pathOrUri }
        cachedEntries = deduped
        localIndex.replaceAll(deduped)
        deduped
    }

    suspend fun findFiles(
        context: Context,
        nameQuery: String,
        typeRaw: String? = null,
        maxAgeDays: Int? = null,
        limit: Int = 8,
    ): List<FileIndexEntry> {
        refreshIndexMetadataOnly(context)
        val typeFilter = parseTypeFilter(typeRaw)
        val dateFilter = when {
            maxAgeDays == null || maxAgeDays <= 0 -> DateFilter.ANY
            maxAgeDays <= 1 -> DateFilter.DAY
            maxAgeDays <= 7 -> DateFilter.WEEK
            else -> DateFilter.MONTH
        }
        return localIndex.search(
            FileSearchQuery(
                nameContains = nameQuery,
                typeFilter = typeFilter,
                dateFilter = dateFilter,
            ),
            limit = limit,
        )
    }

    fun findCachedByIdOrName(id: String?, name: String?): FileIndexEntry? {
        if (!id.isNullOrBlank()) {
            cachedEntries.firstOrNull { it.id == id }?.let { return it }
        }
        val needle = name?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (needle.isNotEmpty()) {
            cachedEntries.firstOrNull { it.displayName.lowercase(Locale.ROOT) == needle }?.let { return it }
            cachedEntries.firstOrNull { it.displayName.lowercase(Locale.ROOT).contains(needle) }?.let { return it }
        }
        return null
    }

    fun currentTargetProviderLabel(context: Context): String {
        val cfg = KeyManagerStore.create(context).loadJobModelConfig()
        val provider = if (cfg.chatModel.startsWith("gpt-")) ProviderType.OPENAI else ProviderType.GEMINI
        return "${provider.displayName} (${cfg.chatModel})"
    }

    /**
     * MUST only be called AFTER explicit per-file, per-task tap-Allow user consent!
     * Extracts text locally, sends only relevant snippets wrapped as untrusted data,
     * cites `[filename | Page N]`, and wipes temp files immediately in `finally`.
     */
    suspend fun readAndSummarizeAfterConsent(
        context: Context,
        entry: FileIndexEntry,
        question: String,
    ): FileAnswerResult {
        val appCtx = context.applicationContext
        val tempStore = FileTempStore.create(appCtx.filesDir)
        val taskId = UUID.randomUUID().toString()
        val keyManager = KeyManagerStore.create(appCtx)
        val router = ProviderRouter(
            keyManager = keyManager,
            clients = mapOf(
                ProviderType.GEMINI to GeminiProviderClient(),
                ProviderType.OPENAI to OpenAiProviderClient(),
            ),
        )
        return try {
            val extracted = withContext(Dispatchers.IO) {
                val stream = if (entry.isContentUri) {
                    appCtx.contentResolver.openInputStream(Uri.parse(entry.pathOrUri))
                } else {
                    val f = File(entry.pathOrUri)
                    if (f.exists() && f.canRead()) f.inputStream() else null
                }
                if (stream == null) {
                    ExtractedFileResult(entry.displayName, entry.sizeBytes, emptyList(), "Could not open file.")
                } else {
                    stream.use { LocalFileExtractor.extract(entry.displayName, entry.extension, entry.sizeBytes, it) }
                }
            }
            if (extracted.pages.isEmpty()) {
                return FileAnswerResult(
                    fileName = entry.displayName,
                    providerUsed = "Local extractor",
                    answer = extracted.note ?: "No readable text found in ${entry.displayName}.",
                    citations = emptyList(),
                    tempCleared = true,
                )
            }
            val snippets = LocalFileExtractor.selectRelevantSnippets(extracted, question)
            withContext(Dispatchers.IO) {
                tempStore.writeExtractedTemp(
                    taskId = taskId,
                    fileId = entry.id,
                    content = snippets.joinToString("\n\n") { "[Page ${it.pageNumber}]\n${it.text}" },
                )
            }
            val (sysPrompt, userPrompt) = LocalFileExtractor.buildUntrustedDataPrompt(
                question = "Give a brief, clear summary answering: $question",
                snippets = snippets,
            )
            RequestCounter.recordRequest()
            val routed = router.route(
                job = JobRole.CHAT,
                systemPrompt = sysPrompt,
                messages = listOf(UnifiedChatMessage(role = "user", text = userPrompt)),
                confirmPaidSwitch = { _, _, _ -> false },
            )
            val citations = snippets.map { "${it.fileName} | Page ${it.pageNumber}" }.distinct()
            val answer = routed.success?.text
                ?: routed.exhaustedReason
                ?: "Could not reach an AI provider to summarize this file."
            FileAnswerResult(
                fileName = entry.displayName,
                providerUsed = routed.activeNotice.ifBlank { currentTargetProviderLabel(appCtx) },
                answer = answer,
                citations = citations,
                tempCleared = true,
            )
        } finally {
            withContext(Dispatchers.IO) { tempStore.clearForTask(taskId) }
        }
    }

    fun parseTypeFilter(raw: String?): FileTypeFilter {
        val clean = raw?.trim()?.lowercase(Locale.ROOT).orEmpty()
        return when (clean) {
            "pdf" -> FileTypeFilter.PDF
            "doc", "docx", "document", "word" -> FileTypeFilter.DOCX
            "txt", "text", "md", "csv", "json", "log", "notes" -> FileTypeFilter.TXT
            "img", "image", "photo", "png", "jpg", "jpeg" -> FileTypeFilter.IMAGE
            else -> FileTypeFilter.ALL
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
                out.add(
                    FileIndexEntry(
                        id = f.absolutePath.hashCode().toString(),
                        displayName = f.name,
                        extension = f.extension.lowercase(Locale.ROOT),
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
        context: Context,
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
            context.contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                while (cursor.moveToNext() && out.size < maxItems) {
                    val docId = cursor.getString(0) ?: continue
                    val name = cursor.getString(1) ?: continue
                    val mime = cursor.getString(2).orEmpty()
                    val size = cursor.getLong(3)
                    val modified = cursor.getLong(4)
                    if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                        walkTreeMetadataOnly(context, treeUri, docId, depth + 1, out, maxItems)
                    } else {
                        val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                        out.add(
                            FileIndexEntry(
                                id = docUri.toString().hashCode().toString(),
                                displayName = name,
                                extension = name.substringAfterLast('.', "").lowercase(Locale.ROOT),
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
}
