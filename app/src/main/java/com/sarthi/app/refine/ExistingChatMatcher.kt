package com.sarthi.app.refine

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.Locale

data class ChatCandidate(
    val displayName: String,
    val username: String = "",
    val nickname: String = "",
    val nodeId: Int = -1,
    val isExistingChat: Boolean = true,
    val score: Double = 0.0,
) {
    fun shortLabel(): String = buildString {
        append(displayName.ifBlank { username })
        if (username.isNotBlank() && !displayName.contains(username, ignoreCase = true)) {
            append(" (@${username.removePrefix("@")})")
        }
    }
}

sealed class ChatMatchResult {
    data class SingleMatch(val candidate: ChatCandidate) : ChatMatchResult()
    data class MultipleMatches(val candidates: List<ChatCandidate>) : ChatMatchResult()
    data class NoMatch(
        val reason: String,
        val unchattedProfilesIgnored: Int = 0,
    ) : ChatMatchResult()
}

/**
 * Matches a spoken recipient name strictly against EXISTING chats (names, usernames,
 * nicknames, and close spellings via Levenshtein similarity).
 * Ignores unchatted/suggested profiles unless [allowNewPerson] is explicitly true.
 */
object ExistingChatMatcher {

    private const val MIN_FUZZY_SCORE = 0.70
    private val json = Json { ignoreUnknownKeys = true }

    private val NON_EXISTING_SECTION_HEADERS = listOf(
        "more accounts",
        "suggested",
        "accounts",
        "people you may know",
        "discover",
        "contacts on whatsapp",
        "not on whatsapp",
        "invite to whatsapp",
        "global search",
        "other people",
        "channels",
    )

    private val IGNORE_ROW_LABELS = setOf(
        "search", "chats", "calls", "updates", "communities", "back", "camera",
        "new chat", "new message", "home", "reels", "profile", "direct", "messages",
        "primary", "general", "requests", "notes", "your note", "meta ai",
    )

    fun levenshteinDistance(a: String, b: String): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        var prev = IntArray(b.length + 1) { it }
        var cur = IntArray(b.length + 1)
        for (i in 1..a.length) {
            cur[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                cur[j] = minOf(
                    cur[j - 1] + 1,
                    prev[j] + 1,
                    prev[j - 1] + cost,
                )
            }
            val tmp = prev
            prev = cur
            cur = tmp
        }
        return prev[b.length]
    }

    fun similarity(a: String, b: String): Double {
        val na = a.trim().lowercase(Locale.ROOT)
        val nb = b.trim().lowercase(Locale.ROOT)
        if (na.isEmpty() || nb.isEmpty()) return 0.0
        if (na == nb) return 1.0
        val maxLen = maxOf(na.length, nb.length)
        return 1.0 - (levenshteinDistance(na, nb).toDouble() / maxLen.toDouble())
    }

    fun scoreCandidate(query: String, candidate: ChatCandidate): Double {
        val q = query.trim().removePrefix("@").lowercase(Locale.ROOT)
        if (q.isEmpty()) return 0.0

        val fields = listOf(
            candidate.displayName.trim().lowercase(Locale.ROOT),
            candidate.username.trim().removePrefix("@").lowercase(Locale.ROOT),
            candidate.nickname.trim().lowercase(Locale.ROOT),
        ).filter { it.isNotEmpty() }

        var best = 0.0
        for (field in fields) {
            if (field == q) return 1.0
            if (field.startsWith(q)) best = maxOf(best, 0.93)
            val words = field.split(Regex("""[\s._-]+""")).filter { it.isNotEmpty() }
            if (words.any { it == q }) best = maxOf(best, 0.91)
            if (words.any { it.startsWith(q) && q.length >= 2 }) best = maxOf(best, 0.85)
            if (field.contains(q) && q.length >= 3) best = maxOf(best, 0.80)
            best = maxOf(best, similarity(q, field))
            for (word in words) {
                best = maxOf(best, similarity(q, word))
            }
        }
        return best
    }

    fun matchCandidates(
        query: String,
        candidates: List<ChatCandidate>,
        allowNewPerson: Boolean = false,
    ): ChatMatchResult {
        val cleanQ = query.trim()
        if (cleanQ.isEmpty()) {
            return ChatMatchResult.NoMatch("No recipient name provided.")
        }

        val scoredExisting = mutableListOf<ChatCandidate>()
        var unchattedMatches = 0

        val minThreshold = if (cleanQ.length >= 4) 0.60 else 0.70
        for (c in candidates) {
            val score = scoreCandidate(cleanQ, c)
            if (score < minThreshold) continue
            if (c.isExistingChat || allowNewPerson) {
                scoredExisting.add(c.copy(score = score))
            } else {
                unchattedMatches++
            }
        }

        if (scoredExisting.isEmpty()) {
            return if (unchattedMatches > 0) {
                ChatMatchResult.NoMatch(
                    reason = "No existing chat found for \"$cleanQ\" (ignored $unchattedMatches unchatted profile(s); I won't message a new person unless you explicitly ask).",
                    unchattedProfilesIgnored = unchattedMatches,
                )
            } else {
                ChatMatchResult.NoMatch("No existing chat found matching \"$cleanQ\".")
            }
        }

        val sorted = scoredExisting.sortedByDescending { it.score }
        val top = sorted.first()
        if (sorted.size == 1) {
            return ChatMatchResult.SingleMatch(top)
        }
        val second = sorted[1]
        // Only auto-pick when the top match is clearly unambiguous (exact and strictly ahead).
        return if (top.score >= 0.99 && second.score < 0.95) {
            ChatMatchResult.SingleMatch(top)
        } else {
            ChatMatchResult.MultipleMatches(sorted.take(5))
        }
    }

    /**
     * Parses visible inbox rows from WhatsApp/Instagram/messaging screen JSON.
     * Any rows appearing BELOW section headers like "More accounts", "Suggested", or
     * "Contacts on WhatsApp" are marked `isExistingChat = false` so new profiles are never auto-messaged.
     */
    fun parseInboxCandidatesFromScreenJson(screenJson: String): List<ChatCandidate> {
        val nodes = runCatching {
            json.parseToJsonElement(screenJson).jsonObject["nodes"]?.jsonArray
        }.getOrNull() ?: return emptyList()

        val out = mutableListOf<ChatCandidate>()
        var inNonExistingSection = false
        val seen = mutableSetOf<String>()

        for (el in nodes) {
            val obj = el.jsonObject
            val text = obj["text"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val desc = obj["desc"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val label = text.ifEmpty { desc }
            if (label.isEmpty() || label.length > 80) continue
            val lower = label.lowercase(Locale.ROOT)
            if (NON_EXISTING_SECTION_HEADERS.any { lower == it || lower.startsWith(it) }) {
                inNonExistingSection = true
                continue
            }
            if (lower in IGNORE_ROW_LABELS) continue
            val clickable = obj["clickable"]?.jsonPrimitive?.contentOrNull == "true"
            val id = obj["id"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: -1
            if (!clickable && !label.startsWith("@")) continue
            val cleanKey = lower
            if (!seen.add(cleanKey)) continue

            val username = if (label.startsWith("@")) label else ""
            out.add(
                ChatCandidate(
                    displayName = label,
                    username = username,
                    nodeId = id,
                    isExistingChat = !inNonExistingSection,
                ),
            )
        }
        return out
    }
}
