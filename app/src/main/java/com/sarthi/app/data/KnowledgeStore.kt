package com.sarthi.app.data

import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

@Serializable
data class KnowledgeEntry(
    val id: String,
    val key: String,
    val value: String,
    val category: String = "developer",
)

interface KnowledgeStore {
    fun loadEntries(): List<KnowledgeEntry>
    fun addEntry(key: String, value: String, category: String = "custom"): KnowledgeEntry
    fun deleteEntry(id: String)
    fun resetDefaults(): List<KnowledgeEntry>
}

/**
 * Empty by default for public releases — zero personal developer info is bundled
 * or injected into prompts. Users may optionally add their own entries on-device.
 */
object DefaultKnowledge {
    val seedEntries: List<KnowledgeEntry> = emptyList()
}

object KnowledgeFormatter {
    const val DEFAULT_MAX_CHARS = 1_500

    fun formatForPrompt(
        entries: List<KnowledgeEntry>,
        maxChars: Int = DEFAULT_MAX_CHARS,
    ): String {
        if (entries.isEmpty()) return ""
        val sb = StringBuilder()
        sb.append("Local knowledge base (facts provided by the owner — use to answer questions accurately):\n")
        for (entry in entries) {
            val line = "- ${entry.key}: ${entry.value}\n"
            if (sb.length + line.length > maxChars) break
            sb.append(line)
        }
        return sb.toString().trimEnd()
    }
}

/**
 * Atomic JSON file-backed local knowledge store in app-private filesDir.
 * Zero extra dependencies; auto-seeds basic developer facts on first run.
 */
class FileKnowledgeStore(
    private val file: File,
    private val defaults: List<KnowledgeEntry> = DefaultKnowledge.seedEntries,
) : KnowledgeStore {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @Synchronized
    override fun loadEntries(): List<KnowledgeEntry> {
        if (!file.exists()) {
            writeEntries(defaults)
            return defaults
        }
        val parsed = runCatching {
            json.decodeFromString<List<KnowledgeEntry>>(file.readText(Charsets.UTF_8))
        }.getOrNull()
        if (parsed == null) {
            writeEntries(defaults)
            return defaults
        }
        return parsed
    }

    @Synchronized
    override fun addEntry(key: String, value: String, category: String): KnowledgeEntry {
        val cleanKey = key.trim()
        val cleanValue = value.trim()
        val current = loadEntries().toMutableList()
        val existingIdx = current.indexOfFirst { it.key.equals(cleanKey, ignoreCase = true) }
        val entry = KnowledgeEntry(
            id = if (existingIdx >= 0) current[existingIdx].id else UUID.randomUUID().toString(),
            key = cleanKey,
            value = cleanValue,
            category = category.trim().ifEmpty { "custom" },
        )
        if (existingIdx >= 0) {
            current[existingIdx] = entry
        } else {
            current.add(entry)
        }
        writeEntries(current)
        return entry
    }

    @Synchronized
    override fun deleteEntry(id: String) {
        val updated = loadEntries().filterNot { it.id == id }
        writeEntries(updated)
    }

    @Synchronized
    override fun resetDefaults(): List<KnowledgeEntry> {
        writeEntries(defaults)
        return defaults
    }

    private fun writeEntries(entries: List<KnowledgeEntry>) {
        file.parentFile?.mkdirs()
        val temp = File(file.parentFile, "${file.name}.tmp")
        temp.writeText(json.encodeToString(entries), Charsets.UTF_8)
        if (!temp.renameTo(file)) {
            file.writeText(json.encodeToString(entries), Charsets.UTF_8)
            temp.delete()
        }
    }

    companion object {
        const val FILE_NAME = "nextera_knowledge.json"

        fun create(context: Context): FileKnowledgeStore =
            FileKnowledgeStore(File(context.filesDir, FILE_NAME))
    }
}
