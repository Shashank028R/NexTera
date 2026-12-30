package com.sarthi.app.safety

import java.security.MessageDigest
import java.util.Locale

enum class ApprovalEntryState {
    PENDING,
    APPROVED_OR_RUNNING,
    COMPLETED,
    CANCELLED,
}

sealed class AcquireApprovalResult {
    data class Acquired(val requestId: String) : AcquireApprovalResult()
    data class SkipDuplicate(val requestId: String, val reason: String) : AcquireApprovalResult()
}

/**
 * Tracks approval requests by deterministic fingerprint so retries of the exact same
 * action (duplicate tool call, TaskRunner retry while running/just-approved) are ignored,
 * while a deliberate new user request in a later turn (or after the retry cooldown expires)
 * is allowed to ask for fresh approval normally.
 *
 * Logs/IDs use only a short SHA-256 prefix — never phone numbers, names, or message text.
 */
class ApprovalDeduplicator(
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val retrySuppressionWindowMs: Long = DEFAULT_RETRY_SUPPRESSION_MS,
) {
    private data class Entry(
        val requestId: String,
        val state: ApprovalEntryState,
        val userTurnSeq: Long,
        val updatedAtMs: Long,
    )

    private val lock = Any()
    private val entries = LinkedHashMap<String, Entry>()

    fun tryAcquire(
        fingerprint: String,
        userTurnSeq: Long,
    ): AcquireApprovalResult = synchronized(lock) {
        val now = clockMs()
        pruneStale(now)
        val normKey = normalizeKey(fingerprint)
        val requestId = shortId(normKey)
        val existing = entries[normKey]

        if (existing != null) {
            when (existing.state) {
                ApprovalEntryState.PENDING -> {
                    return@synchronized AcquireApprovalResult.SkipDuplicate(
                        requestId = existing.requestId,
                        reason = "already_pending",
                    )
                }

                ApprovalEntryState.APPROVED_OR_RUNNING -> {
                    return@synchronized AcquireApprovalResult.SkipDuplicate(
                        requestId = existing.requestId,
                        reason = "already_approved_or_running",
                    )
                }

                ApprovalEntryState.COMPLETED -> {
                    val sameTurn = existing.userTurnSeq == userTurnSeq
                    val withinWindow = (now - existing.updatedAtMs) < retrySuppressionWindowMs
                    if (sameTurn || withinWindow) {
                        return@synchronized AcquireApprovalResult.SkipDuplicate(
                            requestId = existing.requestId,
                            reason = if (sameTurn) "already_completed_same_turn" else "recent_completion_cooldown",
                        )
                    }
                }

                ApprovalEntryState.CANCELLED -> {
                    // Explicit retry after a previous cancel is allowed only if not inside an instant loop.
                    if (existing.userTurnSeq == userTurnSeq && (now - existing.updatedAtMs) < CANCEL_RETRY_GUARD_MS) {
                        return@synchronized AcquireApprovalResult.SkipDuplicate(
                            requestId = existing.requestId,
                            reason = "cancelled_same_turn_cooldown",
                        )
                    }
                }
            }
        }

        entries[normKey] = Entry(
            requestId = requestId,
            state = ApprovalEntryState.PENDING,
            userTurnSeq = userTurnSeq,
            updatedAtMs = now,
        )
        AcquireApprovalResult.Acquired(requestId)
    }

    fun markApprovedOrRunning(fingerprint: String) = synchronized(lock) {
        updateState(fingerprint, ApprovalEntryState.APPROVED_OR_RUNNING)
    }

    fun markCompleted(fingerprint: String) = synchronized(lock) {
        updateState(fingerprint, ApprovalEntryState.COMPLETED)
    }

    fun markCancelled(fingerprint: String) = synchronized(lock) {
        updateState(fingerprint, ApprovalEntryState.CANCELLED)
    }

    fun clear() = synchronized(lock) {
        entries.clear()
    }

    private fun updateState(fingerprint: String, newState: ApprovalEntryState) {
        val normKey = normalizeKey(fingerprint)
        val existing = entries[normKey] ?: return
        entries[normKey] = existing.copy(state = newState, updatedAtMs = clockMs())
    }

    private fun pruneStale(now: Long) {
        val it = entries.entries.iterator()
        while (it.hasNext()) {
            val e = it.next().value
            val isTerminal = e.state == ApprovalEntryState.COMPLETED || e.state == ApprovalEntryState.CANCELLED
            if (isTerminal && (now - e.updatedAtMs) > STALE_RETENTION_MS) {
                it.remove()
            }
        }
    }

    private fun normalizeKey(fingerprint: String): String =
        fingerprint.trim().lowercase(Locale.ROOT).replace(Regex("""\s+"""), " ")

    companion object {
        const val DEFAULT_RETRY_SUPPRESSION_MS = 15_000L
        private const val CANCEL_RETRY_GUARD_MS = 1_500L
        private const val STALE_RETENTION_MS = 5 * 60_000L

        fun shortId(key: String): String {
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(key.toByteArray(Charsets.UTF_8))
            return buildString(8) {
                for (i in 0 until 4) {
                    append("%02x".format(digest[i]))
                }
            }
        }
    }
}
