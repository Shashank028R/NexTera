package com.sarthi.app.files

import java.io.File
import java.util.Locale

/**
 * Metadata-only local file index.
 * Searching by name, type, and date reads ZERO file contents.
 */
class LocalFileIndex {
    private val entries = mutableListOf<FileIndexEntry>()

    @Synchronized
    fun replaceAll(items: List<FileIndexEntry>) {
        entries.clear()
        entries.addAll(items)
    }

    @Synchronized
    fun count(): Int = entries.size

    @Synchronized
    fun search(query: FileSearchQuery, limit: Int = 60): List<FileIndexEntry> {
        val needle = query.nameContains.trim().lowercase(Locale.ROOT)
        val minModified = query.dateFilter.maxAgeMs?.let { query.nowMs - it }
        return entries.asSequence()
            .filter { entry ->
                (needle.isEmpty() || entry.displayName.lowercase(Locale.ROOT).contains(needle)) &&
                    (query.typeFilter == FileTypeFilter.ALL || entry.extension.lowercase(Locale.ROOT) in query.typeFilter.extensions) &&
                    (minModified == null || entry.lastModifiedMs >= minModified)
            }
            .sortedByDescending { it.lastModifiedMs }
            .take(limit)
            .toList()
    }
}

/**
 * Manages app-private temporary extracted text & copies.
 * - Never touches, modifies, or deletes any original user file.
 * - Cleaned automatically when a task/chat ends, on app startup, and on "Clear now".
 */
class FileTempStore(
    private val tempDir: File,
) {
    init {
        if (!tempDir.exists()) tempDir.mkdirs()
    }

    fun writeExtractedTemp(taskId: String, fileId: String, content: String): File {
        if (!tempDir.exists()) tempDir.mkdirs()
        val safeTask = sanitize(taskId)
        val safeFile = sanitize(fileId)
        val out = File(tempDir, "${safeTask}_${safeFile}.txt")
        out.writeText(content, Charsets.UTF_8)
        return out
    }

    fun listTempFiles(): List<File> = tempDir.listFiles()?.filter { it.isFile }.orEmpty()

    fun totalTempBytes(): Long = listTempFiles().sumOf { it.length() }

    fun clearForTask(taskId: String): Int {
        val prefix = "${sanitize(taskId)}_"
        var deleted = 0
        for (f in listTempFiles()) {
            if (f.name.startsWith(prefix) && f.delete()) deleted++
        }
        return deleted
    }

    fun clearAll(): Int {
        var deleted = 0
        for (f in listTempFiles()) {
            if (f.delete()) deleted++
        }
        return deleted
    }

    private fun sanitize(raw: String): String =
        raw.replace(Regex("""[^a-zA-Z0-9_-]"""), "_").take(32).ifEmpty { "tmp" }

    companion object {
        const val DIR_NAME = "nextera_file_tmp"

        fun create(filesDir: File): FileTempStore = FileTempStore(File(filesDir, DIR_NAME))
    }
}

/**
 * Strictly enforces per-file, per-task tap-Allow consent before any file bytes are read.
 */
class FileConsentLedger {
    private val granted = mutableSetOf<String>()

    @Synchronized
    fun grant(taskId: String, fileId: String) {
        granted.add(key(taskId, fileId))
    }

    @Synchronized
    fun isGranted(taskId: String, fileId: String): Boolean = key(taskId, fileId) in granted

    @Synchronized
    fun revokeTask(taskId: String) {
        val prefix = "$taskId::"
        granted.removeAll { it.startsWith(prefix) }
    }

    @Synchronized
    fun clearAll() {
        granted.clear()
    }

    private fun key(taskId: String, fileId: String) = "$taskId::$fileId"
}
