package com.sarthi.app.history

import android.content.Context
import com.sarthi.app.agent.FileTaskStateStore
import com.sarthi.app.chat.ChatDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Date
import java.util.Locale

data class HistoryRecord(
    val source: String, // "chat", "voice", or "task"
    val role: String,
    val text: String,
    val timestampMs: Long,
)

data class HistoryMatch(
    val source: String,
    val whenLabel: String,
    val snippet: String,
    val timestampMs: Long,
)

object SensitiveTextFilter {
    private val PASSWORD_ASSIGN = Regex(
        """\b(password|passwd|passcode|mpin|upi\s*pin|cvv|pin|otp|verification\s*code|secret\s*code)\b(\s*(is|:|=|hai))?\s*([^\s,;.]{2,})""",
        RegexOption.IGNORE_CASE,
    )
    private val BARE_OTP_CONTEXT = Regex(
        """\b(otp|one[- ]time\s*password|verification\s*code|login\s*code|passcode|pin)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val DIGITS_4_TO_8 = Regex("""\b\d{4,8}\b""")

    /**
     * Returns true if text likely contains a password, PIN, CVV, or OTP.
     */
    fun containsSensitiveValue(text: String): Boolean {
        if (text.isBlank()) return false
        if (PASSWORD_ASSIGN.containsMatchIn(text)) return true
        if (BARE_OTP_CONTEXT.containsMatchIn(text) && DIGITS_4_TO_8.containsMatchIn(text)) return true
        return false
    }

    /**
     * Redacts likely passwords/OTPs before storing or returning history snippets.
     */
    fun redact(text: String): String {
        if (text.isBlank()) return text
        var out = PASSWORD_ASSIGN.replace(text) { m -> "${m.groupValues[1]} [redacted]" }
        if (BARE_OTP_CONTEXT.containsMatchIn(out)) {
            out = DIGITS_4_TO_8.replace(out, "[redacted]")
        }
        return out
    }
}

object HistorySearchEngine {
    const val DEFAULT_MAX_RESULTS = 5
    const val MAX_SNIPPET_CHARS = 180

    fun parseDateFilter(rawDate: String?, today: LocalDate = LocalDate.now()): LocalDate? {
        val clean = rawDate?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() } ?: return null
        return when (clean) {
            "today", "aaj" -> today
            "yesterday", "kal" -> today.minusDays(1)
            else -> runCatching { LocalDate.parse(clean) }.getOrNull()
        }
    }

    fun search(
        records: List<HistoryRecord>,
        query: String,
        dateFilter: String? = null,
        maxResults: Int = DEFAULT_MAX_RESULTS,
        zoneId: ZoneId = ZoneId.systemDefault(),
        today: LocalDate = LocalDate.now(zoneId),
    ): List<HistoryMatch> {
        val targetDate = parseDateFilter(dateFilter, today)
        val tokens = query.lowercase(Locale.ROOT)
            .split(Regex("""\s+"""))
            .map { it.trim() }
            .filter { it.length >= 2 }

        val dateFmt = SimpleDateFormat("dd MMM yyyy, HH:mm", Locale.getDefault())
        return records
            .asSequence()
            .filter { rec ->
                if (rec.text.isBlank()) return@filter false
                if (SensitiveTextFilter.containsSensitiveValue(rec.text)) return@filter false
                if (targetDate != null) {
                    val recDate = Instant.ofEpochMilli(rec.timestampMs).atZone(zoneId).toLocalDate()
                    if (recDate != targetDate) return@filter false
                }
                true
            }
            .mapNotNull { rec ->
                val lower = rec.text.lowercase(Locale.ROOT)
                val score = if (tokens.isEmpty()) {
                    1
                } else {
                    tokens.count { tok -> lower.contains(tok) }
                }
                if (score == 0) return@mapNotNull null
                val snippet = SensitiveTextFilter.redact(rec.text.trim())
                    .replace(Regex("""\s+"""), " ")
                    .take(MAX_SNIPPET_CHARS)
                score to HistoryMatch(
                    source = rec.source,
                    whenLabel = dateFmt.format(Date(rec.timestampMs)),
                    snippet = snippet,
                    timestampMs = rec.timestampMs,
                )
            }
            .sortedWith(compareByDescending<Pair<Int, HistoryMatch>> { it.first }.thenByDescending { it.second.timestampMs })
            .take(maxResults)
            .map { it.second }
            .toList()
    }
}

object HistoryRecallPreferences {
    const val PREFS_NAME = "nextera_history_prefs"
    private const val KEY_ENABLED = "history_recall_enabled"

    fun isEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_ENABLED, true)

    fun setEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_ENABLED, enabled)
            .apply()
    }
}

object HistoryRecallHelper {
    suspend fun searchLocalHistory(
        context: Context,
        query: String,
        dateFilter: String?,
        maxResults: Int = HistorySearchEngine.DEFAULT_MAX_RESULTS,
    ): List<HistoryMatch> = withContext(Dispatchers.IO) {
        if (!HistoryRecallPreferences.isEnabled(context)) return@withContext emptyList()
        val records = mutableListOf<HistoryRecord>()

        runCatching {
            val chatMsgs = ChatDatabase.getInstance(context).chatDao().getRecentMessages(limit = 350)
            for (msg in chatMsgs) {
                val cleanText = com.sarthi.app.providers.ChatModelTag.bodyOnly(msg.text)
                if (cleanText.isBlank()) continue
                records.add(
                    HistoryRecord(
                        source = if (msg.source == "voice") "voice" else "chat",
                        role = msg.role,
                        text = cleanText,
                        timestampMs = msg.createdAtMs,
                    ),
                )
            }
        }

        runCatching {
            val tasks = FileTaskStateStore.create(context).loadHistory()
            for (t in tasks) {
                records.add(
                    HistoryRecord(
                        source = "task",
                        role = t.status,
                        text = "${t.goal} — ${t.summary}",
                        timestampMs = t.finishedAtMs,
                    ),
                )
            }
        }

        HistorySearchEngine.search(
            records = records,
            query = query,
            dateFilter = dateFilter,
            maxResults = maxResults,
        )
    }

    suspend fun clearAllHistory(context: Context) = withContext(Dispatchers.IO) {
        runCatching { ChatDatabase.getInstance(context).chatDao().clearAllConversations() }
        runCatching { FileTaskStateStore.create(context).clearHistory() }
    }
}
