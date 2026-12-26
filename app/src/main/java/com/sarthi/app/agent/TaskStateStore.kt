package com.sarthi.app.agent

import android.content.Context
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

interface TaskStateStore {
    fun loadActiveTask(): PersistedTask?
    fun saveActiveTask(task: PersistedTask?)
    fun loadHistory(): List<TaskHistoryEntry>
    fun recordHistory(entry: TaskHistoryEntry)
    fun clearHistory()
}

class InMemoryTaskStateStore : TaskStateStore {
    private var activeTask: PersistedTask? = null
    private val history = mutableListOf<TaskHistoryEntry>()

    override fun loadActiveTask(): PersistedTask? = activeTask
    override fun saveActiveTask(task: PersistedTask?) {
        activeTask = task
    }

    override fun loadHistory(): List<TaskHistoryEntry> = history.toList()

    override fun recordHistory(entry: TaskHistoryEntry) {
        history.add(0, entry)
        while (history.size > FileTaskStateStore.MAX_HISTORY_ENTRIES) {
            history.removeAt(history.lastIndex)
        }
    }

    override fun clearHistory() {
        history.clear()
    }
}

/**
 * Dependency-free atomic JSON file store persisted in app-private filesDir.
 */
class FileTaskStateStore(
    private val file: File,
) : TaskStateStore {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @Synchronized
    override fun loadActiveTask(): PersistedTask? = readSnapshot().activeTask

    @Synchronized
    override fun saveActiveTask(task: PersistedTask?) {
        val current = readSnapshot()
        writeSnapshot(current.copy(activeTask = task))
    }

    @Synchronized
    override fun loadHistory(): List<TaskHistoryEntry> = readSnapshot().history

    @Synchronized
    override fun recordHistory(entry: TaskHistoryEntry) {
        val current = readSnapshot()
        val updated = (listOf(entry) + current.history.filterNot { it.id == entry.id })
            .take(MAX_HISTORY_ENTRIES)
        writeSnapshot(current.copy(history = updated))
    }

    @Synchronized
    override fun clearHistory() {
        val current = readSnapshot()
        writeSnapshot(current.copy(history = emptyList()))
    }

    private fun readSnapshot(): TaskPersistenceSnapshot {
        if (!file.exists()) return TaskPersistenceSnapshot()
        return runCatching {
            json.decodeFromString<TaskPersistenceSnapshot>(file.readText(Charsets.UTF_8))
        }.getOrDefault(TaskPersistenceSnapshot())
    }

    private fun writeSnapshot(snapshot: TaskPersistenceSnapshot) {
        file.parentFile?.mkdirs()
        val temp = File(file.parentFile, "${file.name}.tmp")
        temp.writeText(json.encodeToString(snapshot), Charsets.UTF_8)
        if (!temp.renameTo(file)) {
            file.writeText(json.encodeToString(snapshot), Charsets.UTF_8)
            temp.delete()
        }
    }

    companion object {
        const val FILE_NAME = "nextera_task_state.json"
        const val MAX_HISTORY_ENTRIES = 20

        fun create(context: Context): FileTaskStateStore =
            FileTaskStateStore(File(context.filesDir, FILE_NAME))
    }
}
