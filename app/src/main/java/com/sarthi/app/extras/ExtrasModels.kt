package com.sarthi.app.extras

import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

@Serializable
data class RoutineItem(
    val id: String,
    val name: String,
    val triggerPhrase: String,
    val goal: String,
)

@Serializable
data class ReminderItem(
    val id: String,
    val title: String,
    val triggerAtMs: Long,
    val isCompleted: Boolean = false,
)

object DefaultRoutines {
    val seeds: List<RoutineItem> = listOf(
        RoutineItem(
            id = "routine_good_morning",
            name = "Good morning",
            triggerPhrase = "good morning",
            goal = "Read my notifications and summarize them cleanly.",
        ),
        RoutineItem(
            id = "routine_bluetooth",
            name = "Quick Bluetooth",
            triggerPhrase = "bluetooth check",
            goal = "Open Bluetooth settings.",
        ),
    )
}

class FileRoutinesStore(
    private val file: File,
    private val defaults: List<RoutineItem> = DefaultRoutines.seeds,
) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @Synchronized
    fun loadRoutines(): List<RoutineItem> {
        if (!file.exists()) {
            write(defaults)
            return defaults
        }
        return runCatching {
            json.decodeFromString<List<RoutineItem>>(file.readText(Charsets.UTF_8))
        }.getOrDefault(defaults)
    }

    @Synchronized
    fun addRoutine(name: String, triggerPhrase: String, goal: String): RoutineItem {
        val item = RoutineItem(
            id = UUID.randomUUID().toString(),
            name = name.trim(),
            triggerPhrase = normalizeCommand(triggerPhrase),
            goal = goal.trim(),
        )
        write(loadRoutines() + item)
        return item
    }

    @Synchronized
    fun updateRoutine(id: String, name: String, triggerPhrase: String, goal: String): RoutineItem? {
        val cleanName = name.trim()
        val cleanGoal = goal.trim()
        if (cleanName.isEmpty() || cleanGoal.isEmpty()) return null
        val normalizedTrigger = normalizeCommand(triggerPhrase.ifBlank { cleanName })
        var updatedItem: RoutineItem? = null
        val nextList = loadRoutines().map { existing ->
            if (existing.id == id) {
                existing.copy(
                    name = cleanName,
                    triggerPhrase = normalizedTrigger,
                    goal = cleanGoal,
                ).also { updatedItem = it }
            } else {
                existing
            }
        }
        if (updatedItem != null) write(nextList)
        return updatedItem
    }

    @Synchronized
    fun deleteRoutine(id: String) {
        write(loadRoutines().filterNot { it.id == id })
    }

    /**
     * Exact whole-command trigger match (NOT substring matching) after lowercasing,
     * stripping surrounding punctuation, and collapsing whitespace.
     */
    fun findByTrigger(spokenText: String): RoutineItem? {
        val normalizedInput = normalizeCommand(spokenText)
        if (normalizedInput.isEmpty()) return null
        return loadRoutines().firstOrNull { r ->
            val trig = normalizeCommand(r.triggerPhrase)
            trig.isNotEmpty() && normalizedInput == trig
        }
    }

    private fun write(items: List<RoutineItem>) {
        file.parentFile?.mkdirs()
        val temp = File(file.parentFile, "${file.name}.tmp")
        temp.writeText(json.encodeToString(items), Charsets.UTF_8)
        if (!temp.renameTo(file)) {
            file.writeText(json.encodeToString(items), Charsets.UTF_8)
            temp.delete()
        }
    }

    companion object {
        const val FILE_NAME = "nextera_routines.json"

        fun normalizeCommand(raw: String): String {
            return raw.trim()
                .lowercase()
                .replace(Regex("""[.,!?;:'"“”‘’()\[\]{}]+"""), " ")
                .replace(Regex("""\s+"""), " ")
                .trim()
        }

        fun create(context: Context): FileRoutinesStore =
            FileRoutinesStore(File(context.filesDir, FILE_NAME))
    }
}

class FileRemindersStore(private val file: File) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @Synchronized
    fun loadReminders(): List<ReminderItem> {
        if (!file.exists()) return emptyList()
        return runCatching {
            json.decodeFromString<List<ReminderItem>>(file.readText(Charsets.UTF_8))
                .sortedBy { it.triggerAtMs }
        }.getOrDefault(emptyList())
    }

    @Synchronized
    fun addReminder(title: String, triggerAtMs: Long): ReminderItem {
        val item = ReminderItem(
            id = UUID.randomUUID().toString(),
            title = title.trim(),
            triggerAtMs = triggerAtMs,
            isCompleted = false,
        )
        write(loadReminders() + item)
        return item
    }

    @Synchronized
    fun markCompleted(id: String) {
        write(loadReminders().map { if (it.id == id) it.copy(isCompleted = true) else it })
    }

    @Synchronized
    fun deleteReminder(id: String) {
        write(loadReminders().filterNot { it.id == id })
    }

    private fun write(items: List<ReminderItem>) {
        file.parentFile?.mkdirs()
        val temp = File(file.parentFile, "${file.name}.tmp")
        temp.writeText(json.encodeToString(items), Charsets.UTF_8)
        if (!temp.renameTo(file)) {
            file.writeText(json.encodeToString(items), Charsets.UTF_8)
            temp.delete()
        }
    }

    companion object {
        const val FILE_NAME = "nextera_reminders.json"

        fun create(context: Context): FileRemindersStore =
            FileRemindersStore(File(context.filesDir, FILE_NAME))
    }
}

object ShareIntentHelper {
    fun formatSharedText(subject: String?, body: String?): String {
        val s = subject?.trim().orEmpty()
        val b = body?.trim().orEmpty()
        return when {
            s.isNotEmpty() && b.isNotEmpty() -> "$s\n$b"
            b.isNotEmpty() -> b
            s.isNotEmpty() -> s
            else -> ""
        }
    }

    fun isLikelyUrl(text: String): Boolean {
        val trimmed = text.trim()
        return trimmed.startsWith("https://") || trimmed.startsWith("http://")
    }
}
