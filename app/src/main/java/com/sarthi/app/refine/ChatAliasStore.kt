package com.sarthi.app.refine

import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.Locale
import java.util.UUID

/**
 * User-approved local shortcut mapping a spoken name (e.g. "Rahul") to a specific existing chat.
 * Saved ONLY after explicit user agreement. Never bypasses recipient readout/approval before sending.
 */
@Serializable
data class ChatAliasEntry(
    val id: String,
    val spokenName: String,
    val appPackage: String,
    val appLabel: String,
    val chatDisplayName: String,
    val username: String = "",
    val createdAtMs: Long = 0L,
)

class ChatAliasStore(
    private val readRaw: () -> String?,
    private val writeRaw: (String) -> Unit,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    private val json = Json { ignoreUnknownKeys = true }

    fun loadAll(): List<ChatAliasEntry> {
        val raw = readRaw()?.takeIf { it.isNotBlank() } ?: return emptyList()
        return runCatching { json.decodeFromString<List<ChatAliasEntry>>(raw) }.getOrDefault(emptyList())
    }

    fun findBySpokenName(spokenName: String, appPackage: String? = null): ChatAliasEntry? {
        val needle = normalize(spokenName)
        if (needle.isEmpty()) return null
        val all = loadAll()
        return all.firstOrNull { entry ->
            normalize(entry.spokenName) == needle &&
                (appPackage.isNullOrBlank() || entry.appPackage.equals(appPackage, ignoreCase = true))
        }
    }

    fun saveApprovedAlias(
        spokenName: String,
        appPackage: String,
        appLabel: String,
        chatDisplayName: String,
        username: String = "",
    ): ChatAliasEntry {
        val cleanSpoken = spokenName.trim()
        require(cleanSpoken.isNotEmpty()) { "Spoken name required" }
        val cleanChat = chatDisplayName.trim()
        require(cleanChat.isNotEmpty()) { "Chat display name required" }
        val entry = ChatAliasEntry(
            id = UUID.randomUUID().toString(),
            spokenName = cleanSpoken,
            appPackage = appPackage.trim(),
            appLabel = appLabel.trim(),
            chatDisplayName = cleanChat,
            username = username.trim().removePrefix("@"),
            createdAtMs = clockMs(),
        )
        val updated = loadAll().filterNot {
            normalize(it.spokenName) == normalize(cleanSpoken) &&
                it.appPackage.equals(entry.appPackage, ignoreCase = true)
        } + entry
        writeRaw(json.encodeToString(updated))
        return entry
    }

    fun delete(id: String) {
        val updated = loadAll().filterNot { it.id == id }
        writeRaw(json.encodeToString(updated))
    }

    fun clearAll() {
        writeRaw("[]")
    }

    private fun normalize(s: String): String =
        s.trim().lowercase(Locale.ROOT).replace(Regex("""\s+"""), " ")

    companion object {
        private const val PREFS_NAME = "nextera_chat_aliases_prefs"
        private const val KEY_ALIASES = "aliases_json"

        fun create(context: Context): ChatAliasStore {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            return ChatAliasStore(
                readRaw = { prefs.getString(KEY_ALIASES, null) },
                writeRaw = { raw -> prefs.edit().putString(KEY_ALIASES, raw).apply() },
            )
        }
    }
}
