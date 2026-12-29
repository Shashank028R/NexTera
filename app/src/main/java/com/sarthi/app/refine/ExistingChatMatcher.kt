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
        "suggested accounts",
        "suggested for you",
        "people you may know",
        "contacts on whatsapp",
        "other contacts",
        "not on whatsapp",
        "invite to whatsapp",
        "global search",
        "other people",
        "discover more",
        "channels to follow",
        "find channels",
    )

    private val EXISTING_SECTION_HEADERS = setOf(
        "chats", "all", "unread", "favorites", "favourites", "groups",
        "messages", "primary", "general", "existing chats",
    )

    private val IGNORE_ROW_LABELS = setOf(
        "search", "chats", "calls", "updates", "communities", "back", "camera",
        "new chat", "new message", "home", "reels", "profile", "direct", "messages",
        "primary", "general", "requests", "notes", "your note", "meta ai",
        "channels", "unread", "favorites", "favourites", "groups", "all", "archived",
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
     * Returns true when a node looks like a profile-picture / avatar icon inside a chat list
     * (e.g., WhatsApp's clickable `ImageView` whose `desc` equals the contact/group name).
     * Tapping these opens the profile photo lightbox instead of the conversation.
     */
    internal fun isLikelyAvatarNode(
        className: String,
        text: String,
        desc: String,
        bounds: List<Int>,
    ): Boolean {
        val cls = className.lowercase(Locale.ROOT)
        val isImageClass = cls.contains("imageview") || cls.contains("imagebutton") || cls.endsWith("image")
        if (!isImageClass) return false
        // Avatars carry no visible text (only contentDescription with the contact/group name).
        if (text.isNotBlank() || desc.isBlank()) return false
        if (bounds.size == 4) {
            val w = (bounds[2] - bounds[0]).coerceAtLeast(0)
            val h = (bounds[3] - bounds[1]).coerceAtLeast(0)
            // Small/square image icon (or left-edge avatar thumbnail).
            if (w in 1..260 && h in 1..260) return true
            if (w > 0 && h > 0 && (w.toFloat() / h.toFloat()) in 0.65f..1.55f && w < 360) return true
        }
        return true
    }

    private fun isRowContainerClass(className: String): Boolean {
        val cls = className.lowercase(Locale.ROOT)
        return cls.contains("relativelayout") ||
            cls.contains("linearlayout") ||
            cls.contains("constraintlayout") ||
            cls.contains("framelayout") ||
            cls.contains("viewgroup") ||
            cls.contains("view")
    }

    private fun looksLikeTimestampOrCount(text: String): Boolean {
        val t = text.trim()
        if (t.matches(Regex("""^\d{1,2}:\d{2}(\s*[apAP][mM])?$"""))) return true
        if (t.equals("yesterday", ignoreCase = true) || t.equals("today", ignoreCase = true)) return true
        if (t.matches(Regex("""^\d{1,2}/\d{1,2}/\d{2,4}$"""))) return true
        if (t.matches(Regex("""^\d+\s+unread\s+messages?$""", RegexOption.IGNORE_CASE))) return true
        return false
    }

    private fun containsBounds(outer: List<Int>, inner: List<Int>): Boolean {
        if (outer.size != 4 || inner.size != 4) return false
        return outer[0] <= inner[0] + 6 &&
            outer[1] <= inner[1] + 6 &&
            outer[2] >= inner[2] - 6 &&
            outer[3] >= inner[3] - 6
    }

    /**
     * Parses visible inbox rows from WhatsApp/Instagram/messaging screen JSON.
     * - NEVER returns a profile-picture / avatar `ImageView` (in WhatsApp groups the avatar
     *   appears before the title TextView with `clickable=true` and `desc=<group name>`).
     * - Prefers the non-avatar chat title `TextView` or wide clickable row container.
     * - Any rows appearing BELOW section headers like "More accounts", "Suggested", or
     *   "Contacts on WhatsApp" are marked `isExistingChat = false`.
     */
    fun parseInboxCandidatesFromScreenJson(screenJson: String): List<ChatCandidate> {
        val nodes = runCatching {
            json.parseToJsonElement(screenJson).jsonObject["nodes"]?.jsonArray
        }.getOrNull() ?: return emptyList()

        // Collect (1) wide single-row clickable containers and (2) avatar ImageView bounds so
        // non-clickable title TextViews (common in WhatsApp groups & Instagram DMs) are ALWAYS
        // found while NEVER picking the avatar ImageView itself.
        val clickableRowBounds = mutableListOf<Pair<Int, List<Int>>>()
        val avatarBounds = mutableListOf<List<Int>>()
        for (el in nodes) {
            val obj = el.jsonObject
            val cls = obj["class"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val text = obj["text"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val desc = obj["desc"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val clickable = obj["clickable"]?.jsonPrimitive?.contentOrNull == "true"
            val id = obj["id"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: -1
            val bounds = obj["bounds"]?.jsonArray?.mapNotNull { it.jsonPrimitive.contentOrNull?.toIntOrNull() }.orEmpty()
            if (isLikelyAvatarNode(cls, text, desc, bounds)) {
                if (bounds.size == 4) avatarBounds.add(bounds)
                continue
            }
            if (clickable && isRowContainerClass(cls) && bounds.size == 4) {
                val width = bounds[2] - bounds[0]
                val height = bounds[3] - bounds[1]
                // Single chat row height only (supports large font/display sizes while excluding full-screen lists).
                if (width >= 400 && height in 70..600) {
                    clickableRowBounds.add(id to bounds)
                }
            }
        }

        val out = mutableListOf<ChatCandidate>()
        var inNonExistingSection = false
        val seen = mutableSetOf<String>()

        for (el in nodes) {
            val obj = el.jsonObject
            val cls = obj["class"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val text = obj["text"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val desc = obj["desc"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val bounds = obj["bounds"]?.jsonArray?.mapNotNull { it.jsonPrimitive.contentOrNull?.toIntOrNull() }.orEmpty()
            val clickable = obj["clickable"]?.jsonPrimitive?.contentOrNull == "true"

            // Skip profile-picture ImageViews completely so tapping a group/contact NEVER opens its photo.
            if (isLikelyAvatarNode(cls, text, desc, bounds)) continue

            val label = text.ifEmpty { desc }
            if (label.isEmpty() || label.length > 80) continue
            val lower = label.lowercase(Locale.ROOT)
            // Only treat NON-clickable exact headers as section markers (never a group/tab/filter chip!).
            if (!clickable && NON_EXISTING_SECTION_HEADERS.any { lower == it }) {
                inNonExistingSection = true
                continue
            }
            if (!clickable && lower in EXISTING_SECTION_HEADERS) {
                inNonExistingSection = false
                continue
            }
            if (lower in IGNORE_ROW_LABELS) continue
            if (looksLikeTimestampOrCount(label)) continue

            val id = obj["id"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: -1
            val enclosingRow = if (!clickable && bounds.size == 4) {
                clickableRowBounds
                    .filter { (_, rowBounds) -> containsBounds(rowBounds, bounds) }
                    .minByOrNull { (_, rowBounds) ->
                        (rowBounds[2] - rowBounds[0]).toLong() * (rowBounds[3] - rowBounds[1]).toLong()
                    }
            } else {
                null
            }
            val besideAvatar = !clickable && bounds.size == 4 && isTitleBesideAvatar(cls, bounds, avatarBounds)

            // Accept clickable non-avatar nodes, @usernames, title TextViews inside a clickable chat row,
            // or non-clickable title TextViews positioned right beside an avatar ImageView.
            if (!clickable && enclosingRow == null && !besideAvatar && !label.startsWith("@")) continue
            if (!seen.add(lower)) continue

            // Tap the enclosing wide chat row container when available (guaranteed to open chat, never avatar);
            // otherwise tap the title TextView (performTap walks up to its clickable row parent).
            val targetNodeId = enclosingRow?.first?.takeIf { it > 0 } ?: id
            val username = if (label.startsWith("@")) label else ""
            out.add(
                ChatCandidate(
                    displayName = label,
                    username = username,
                    nodeId = targetNodeId,
                    isExistingChat = !inNonExistingSection,
                ),
            )
        }
        return out
    }

    private fun isTitleBesideAvatar(
        className: String,
        textBounds: List<Int>,
        avatarBoundsList: List<List<Int>>,
    ): Boolean {
        if (!className.lowercase(Locale.ROOT).contains("textview")) return false
        val textCenterY = (textBounds[1] + textBounds[3]) / 2
        return avatarBoundsList.any { av ->
            val horizontallyAfter = textBounds[0] >= av[2] - 24
            val verticallyAligned = textCenterY in (av[1] - 20)..(av[3] + 20)
            horizontallyAfter && verticallyAligned
        }
    }
}
