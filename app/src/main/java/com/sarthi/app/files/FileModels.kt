package com.sarthi.app.files

import java.util.Locale

enum class FileTypeFilter(val label: String, val extensions: Set<String>) {
    ALL("All", emptySet()),
    PDF("PDF", setOf("pdf")),
    DOCX("DOCX", setOf("docx")),
    TXT("TXT", setOf("txt", "md", "csv", "json", "log", "xml")),
    IMAGE("Images", setOf("png", "jpg", "jpeg", "webp")),
}

enum class DateFilter(val label: String, val maxAgeMs: Long?) {
    ANY("Any", null),
    DAY("24h", 24L * 60 * 60 * 1_000),
    WEEK("7d", 7L * 24 * 60 * 60 * 1_000),
    MONTH("30d", 30L * 24 * 60 * 60 * 1_000),
}

/**
 * Local metadata-only index entry. Searching/indexing NEVER reads file contents.
 */
data class FileIndexEntry(
    val id: String,
    val displayName: String,
    val extension: String,
    val sizeBytes: Long,
    val lastModifiedMs: Long,
    val pathOrUri: String,
    val isContentUri: Boolean = false,
) {
    fun formattedSize(): String = when {
        sizeBytes < 1024 -> "$sizeBytes B"
        sizeBytes < 1024 * 1024 -> "${sizeBytes / 1024} KB"
        else -> String.format(Locale.US, "%.1f MB", sizeBytes / (1024f * 1024f))
    }
}

data class FileSearchQuery(
    val nameContains: String = "",
    val typeFilter: FileTypeFilter = FileTypeFilter.ALL,
    val dateFilter: DateFilter = DateFilter.ANY,
    val nowMs: Long = System.currentTimeMillis(),
)

data class ExtractedPage(
    val pageNumber: Int,
    val text: String,
)

data class ExtractedFileResult(
    val fileName: String,
    val sizeBytes: Long,
    val pages: List<ExtractedPage>,
    val note: String? = null,
)

data class RelevantSnippet(
    val fileName: String,
    val pageNumber: Int,
    val text: String,
    val score: Int,
)

/**
 * Shown to the user before reading ANY file.
 * Consent is strictly per-file, per-task, tap-Allow only.
 */
data class FileReadConsentRequest(
    val taskId: String,
    val file: FileIndexEntry,
    val targetProviderName: String,
    val question: String,
)

data class FileAnswerResult(
    val fileName: String,
    val providerUsed: String,
    val answer: String,
    val citations: List<String>,
    val tempCleared: Boolean,
)
