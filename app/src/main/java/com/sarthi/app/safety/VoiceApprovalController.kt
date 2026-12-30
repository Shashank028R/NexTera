package com.sarthi.app.safety

import java.util.Locale
import java.util.UUID

enum class TranscriptSource {
    LIVE_MIC,
    SPEAKER_PLAYBACK,
    NOTIFICATION,
    SCREEN_TEXT,
    FILE_CONTENT,
    UNKNOWN,
}

enum class SpokenDecision {
    ALLOW,
    DENY,
    UNCLEAR,
}

enum class ApprovalPhase {
    IDLE,
    READING_OUT,
    AWAITING_USER,
    APPROVED,
    DENIED,
}

enum class ApprovalRejectionReason {
    NONE,
    NO_ACTIVE_CHALLENGE,
    NOT_VOICE_ELIGIBLE,
    NON_MIC_SOURCE,
    DEVICE_LOCKED,
    READOUT_NOT_FINISHED,
    SPEAKER_PLAYING,
    ECHO_TAIL,
    EXPIRED,
    ALREADY_CONSUMED,
    UNCLEAR_SPEECH,
    FINGERPRINT_MISMATCH,
}

data class ApprovalToken(
    val challengeId: String,
    val fingerprint: String,
    val expiresAtMs: Long,
    val approvedByVoice: Boolean,
)

data class ActiveApprovalChallenge(
    val challengeId: String,
    val confirm: SafetyDecision.Confirm,
    val fingerprint: String,
    val readoutText: String,
    val createdAtMs: Long,
    var phase: ApprovalPhase,
    val readoutRequired: Boolean = false,
    var readoutFinishedAtMs: Long = 0L,
    var expiresAtMs: Long,
    var unclearCount: Int = 0,
    var consumed: Boolean = false,
    var approvedByVoice: Boolean = false,
)

data class VoiceTranscriptResult(
    val handled: Boolean,
    val decision: SpokenDecision,
    val approved: Boolean,
    val rejectedReason: ApprovalRejectionReason = ApprovalRejectionReason.NONE,
    val retryRequested: Boolean = false,
    val token: ApprovalToken? = null,
)

object ApprovalFingerprint {
    fun compute(
        kind: ApprovalKind,
        packageName: String,
        recipient: String?,
        appOrNumber: String?,
        messageText: String?,
        actionSummary: String = "",
    ): String {
        fun norm(v: String?) = v.orEmpty().trim().replace(Regex("""\s+"""), " ")
        // Canonical key excludes freeform actionSummary wording so model retries with slightly
        // different wording (e.g. "Tap Send" vs "Send message to Rahul") map to the SAME action,
        // while ANY change to recipient, app/number, or message text creates a NEW key!
        val canonicalBody = if (kind == ApprovalKind.OTHER) norm(actionSummary) else norm(messageText)
        return listOf(
            kind.name,
            norm(packageName).lowercase(Locale.ROOT),
            norm(recipient).lowercase(Locale.ROOT),
            norm(appOrNumber).lowercase(Locale.ROOT),
            canonicalBody,
        ).joinToString("|")
    }

    fun buildReadoutText(confirm: SafetyDecision.Confirm): String {
        val recipient = confirm.recipient?.trim()?.takeIf { it.isNotEmpty() } ?: "unknown recipient"
        val appOrNum = confirm.appOrNumber?.trim()?.takeIf { it.isNotEmpty() } ?: confirm.appLabel
        return when (confirm.approvalKind) {
            ApprovalKind.CALL -> {
                if (appOrNum.equals(recipient, ignoreCase = true) || recipient.contains(appOrNum)) {
                    "Call $recipient?"
                } else {
                    "Call $recipient, $appOrNum?"
                }
            }

            ApprovalKind.MESSAGE -> {
                val body = confirm.messageText?.trim()?.takeIf { it.isNotEmpty() }
                when {
                    body != null && body.startsWith("File:") && appOrNum.equals(recipient, ignoreCase = true) ->
                        "Share $body to $appOrNum?"
                    body != null && appOrNum.equals(recipient, ignoreCase = true) ->
                        "Send to $appOrNum: $body?"
                    body != null ->
                        "Message $recipient on $appOrNum: $body?"
                    else ->
                        "Message $recipient on $appOrNum?"
                }
            }

            ApprovalKind.SIGN_IN -> {
                val acct = confirm.recipient?.trim()?.takeIf { it.isNotEmpty() }
                val site = confirm.appOrNumber?.trim()?.takeIf { it.isNotEmpty() } ?: confirm.appLabel
                if (acct != null) "Sign in to $site using $acct?" else "Sign in to $site with Google?"
            }

            ApprovalKind.OTHER -> {
                "${confirm.appLabel}: ${confirm.actionSummary}."
            }
        }
    }
}

/**
 * Deterministic Phase 17 controller enforcing every voice-approval invariant:
 * - Only messages and calls (`voiceApprovalEligible = true`) may be voice-approved.
 * - Accepts "allow" strictly from `TranscriptSource.LIVE_MIC` AFTER readout finishes + echo guard tail.
 * - Rejects playback, notifications, screen text, file content, speaker-active audio, and lock screen.
 * - Unclear speech never approves.
 * - Single-use approval bound to an exact fingerprint; expires in 20s after readout ends.
 */
class VoiceApprovalController(
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val voiceTimeoutMs: Long = VOICE_CONFIRM_TIMEOUT_MS,
    private val echoGuardTailMs: Long = ECHO_GUARD_TAIL_MS,
    private val maxUnclearRetries: Int = 1,
) {
    private val lock = Any()
    private var active: ActiveApprovalChallenge? = null
    private var lastIssuedToken: ApprovalToken? = null
    private var onResolveCallback: ((Boolean, ApprovalToken?) -> Unit)? = null

    fun startChallenge(
        confirm: SafetyDecision.Confirm,
        readoutRequired: Boolean = confirm.voiceApprovalEligible,
        onResolve: (approved: Boolean, token: ApprovalToken?) -> Unit = { _, _ -> },
    ): ActiveApprovalChallenge = synchronized(lock) {
        val now = clockMs()
        val id = UUID.randomUUID().toString()
        val fp = confirm.fingerprint.ifBlank {
            ApprovalFingerprint.compute(
                kind = confirm.approvalKind,
                packageName = confirm.appLabel,
                recipient = confirm.recipient,
                appOrNumber = confirm.appOrNumber,
                messageText = confirm.messageText,
                actionSummary = confirm.actionSummary,
            )
        }
        val initialPhase = if (confirm.voiceApprovalEligible && readoutRequired) {
            ApprovalPhase.READING_OUT
        } else {
            ApprovalPhase.AWAITING_USER
        }
        val challenge = ActiveApprovalChallenge(
            challengeId = id,
            confirm = confirm,
            fingerprint = fp,
            readoutText = ApprovalFingerprint.buildReadoutText(confirm),
            createdAtMs = now,
            phase = initialPhase,
            readoutRequired = confirm.voiceApprovalEligible && readoutRequired,
            readoutFinishedAtMs = if (initialPhase == ApprovalPhase.AWAITING_USER) now else 0L,
            expiresAtMs = if (confirm.voiceApprovalEligible) now + voiceTimeoutMs + READOUT_GRACE_MS else now + TAP_CONFIRM_TIMEOUT_MS,
        )
        active = challenge
        lastIssuedToken = null
        onResolveCallback = onResolve
        challenge
    }

    fun markReadoutFinished(challengeId: String) = synchronized(lock) {
        val ch = active ?: return@synchronized
        if (ch.challengeId != challengeId || ch.phase != ApprovalPhase.READING_OUT) return@synchronized
        val now = clockMs()
        ch.phase = ApprovalPhase.AWAITING_USER
        ch.readoutFinishedAtMs = now
        // Strict 20-second expiry window starting when the readout finishes.
        ch.expiresAtMs = now + voiceTimeoutMs
    }

    /**
     * Marks the currently active READING_OUT challenge as finished (e.g. when Gemini Live emits TurnComplete).
     */
    fun markActiveReadoutFinished(): Boolean = synchronized(lock) {
        val ch = active ?: return@synchronized false
        if (ch.phase != ApprovalPhase.READING_OUT) return@synchronized false
        val now = clockMs()
        ch.phase = ApprovalPhase.AWAITING_USER
        ch.readoutFinishedAtMs = now
        ch.expiresAtMs = now + voiceTimeoutMs
        true
    }

    /**
     * If TTS readout fails, keep the card visible for tap approval ONLY (never silently open voice approval).
     */
    fun markReadoutFailedTapOnly(challengeId: String) = synchronized(lock) {
        val ch = active ?: return@synchronized
        if (ch.challengeId != challengeId) return@synchronized
        ch.phase = ApprovalPhase.AWAITING_USER
        ch.readoutFinishedAtMs = Long.MAX_VALUE / 2
        ch.expiresAtMs = clockMs() + voiceTimeoutMs
    }

    fun activeChallenge(): ActiveApprovalChallenge? = synchronized(lock) { active?.copy() }

    fun isAwaitingVoiceApproval(): Boolean = synchronized(lock) {
        val ch = active ?: return@synchronized false
        ch.confirm.voiceApprovalEligible &&
            !ch.consumed &&
            ch.phase == ApprovalPhase.AWAITING_USER &&
            clockMs() <= ch.expiresAtMs
    }

    fun isReadoutOrTailActive(): Boolean = synchronized(lock) {
        val ch = active ?: return@synchronized false
        if (!ch.confirm.voiceApprovalEligible) return@synchronized false
        if (ch.phase == ApprovalPhase.READING_OUT) return@synchronized true
        val now = clockMs()
        ch.readoutFinishedAtMs in 1..now && (now - ch.readoutFinishedAtMs) < echoGuardTailMs
    }

    /** True ONLY while the confirmation readout itself is still speaking (NOT during post-readout echo tail). */
    fun isReadoutStillPlaying(): Boolean = synchronized(lock) {
        val ch = active ?: return@synchronized false
        ch.confirm.voiceApprovalEligible && !ch.consumed && ch.phase == ApprovalPhase.READING_OUT
    }

    fun submitTapDecision(challengeId: String, approved: Boolean): ApprovalToken? = synchronized(lock) {
        val ch = active ?: return@synchronized null
        if (ch.challengeId != challengeId || ch.consumed) return@synchronized null
        val now = clockMs()
        if (approved && now > ch.expiresAtMs) {
            resolveLocked(approved = false, token = null)
            return@synchronized null
        }
        if (!approved) {
            resolveLocked(approved = false, token = null)
            return@synchronized null
        }
        val token = ApprovalToken(
            challengeId = ch.challengeId,
            fingerprint = ch.fingerprint,
            expiresAtMs = ch.expiresAtMs,
            approvedByVoice = false,
        )
        ch.approvedByVoice = false
        resolveLocked(approved = true, token = token)
        token
    }

    fun submitTranscript(
        transcript: String,
        source: TranscriptSource,
        isDeviceLocked: Boolean,
        isSpeakerPlaying: Boolean,
        hasExternalAudioPlaying: Boolean = false,
    ): VoiceTranscriptResult = synchronized(lock) {
        val ch = active ?: return@synchronized VoiceTranscriptResult(
            handled = false,
            decision = SpokenDecision.UNCLEAR,
            approved = false,
            rejectedReason = ApprovalRejectionReason.NO_ACTIVE_CHALLENGE,
        )
        if (!ch.confirm.voiceApprovalEligible) {
            return@synchronized VoiceTranscriptResult(
                handled = false,
                decision = SpokenDecision.UNCLEAR,
                approved = false,
                rejectedReason = ApprovalRejectionReason.NOT_VOICE_ELIGIBLE,
            )
        }
        if (ch.consumed) {
            return@synchronized VoiceTranscriptResult(
                handled = true,
                decision = SpokenDecision.UNCLEAR,
                approved = false,
                rejectedReason = ApprovalRejectionReason.ALREADY_CONSUMED,
            )
        }
        val now = clockMs()
        if (now > ch.expiresAtMs) {
            resolveLocked(approved = false, token = null)
            return@synchronized VoiceTranscriptResult(
                handled = true,
                decision = SpokenDecision.DENY,
                approved = false,
                rejectedReason = ApprovalRejectionReason.EXPIRED,
            )
        }
        // Provenance check: ONLY live mic transcripts may approve or deny by voice.
        if (source != TranscriptSource.LIVE_MIC) {
            return@synchronized VoiceTranscriptResult(
                handled = true,
                decision = SpokenDecision.UNCLEAR,
                approved = false,
                rejectedReason = ApprovalRejectionReason.NON_MIC_SOURCE,
            )
        }
        // Lock screen check: NEVER accept voice approval on the lock screen.
        if (isDeviceLocked) {
            return@synchronized VoiceTranscriptResult(
                handled = true,
                decision = SpokenDecision.UNCLEAR,
                approved = false,
                rejectedReason = ApprovalRejectionReason.DEVICE_LOCKED,
            )
        }
        // Readout must have completely finished first.
        if (ch.phase != ApprovalPhase.AWAITING_USER || ch.readoutFinishedAtMs <= 0L) {
            return@synchronized VoiceTranscriptResult(
                handled = true,
                decision = SpokenDecision.UNCLEAR,
                approved = false,
                rejectedReason = ApprovalRejectionReason.READOUT_NOT_FINISHED,
            )
        }
        // Speaker/media playback guard against speaker saying "allow".
        if (isSpeakerPlaying || hasExternalAudioPlaying) {
            return@synchronized VoiceTranscriptResult(
                handled = true,
                decision = SpokenDecision.UNCLEAR,
                approved = false,
                rejectedReason = ApprovalRejectionReason.SPEAKER_PLAYING,
            )
        }
        // Echo tail guard right after readout ends.
        if (ch.readoutFinishedAtMs > now || (now - ch.readoutFinishedAtMs) < echoGuardTailMs) {
            return@synchronized VoiceTranscriptResult(
                handled = true,
                decision = SpokenDecision.UNCLEAR,
                approved = false,
                rejectedReason = ApprovalRejectionReason.ECHO_TAIL,
            )
        }

        return@synchronized when (val decision = classifySpokenDecision(transcript)) {
            SpokenDecision.ALLOW -> {
                val token = ApprovalToken(
                    challengeId = ch.challengeId,
                    fingerprint = ch.fingerprint,
                    expiresAtMs = ch.expiresAtMs,
                    approvedByVoice = true,
                )
                ch.approvedByVoice = true
                resolveLocked(approved = true, token = token)
                VoiceTranscriptResult(
                    handled = true,
                    decision = SpokenDecision.ALLOW,
                    approved = true,
                    token = token,
                )
            }

            SpokenDecision.DENY -> {
                resolveLocked(approved = false, token = null)
                VoiceTranscriptResult(
                    handled = true,
                    decision = SpokenDecision.DENY,
                    approved = false,
                )
            }

            SpokenDecision.UNCLEAR -> {
                if (ch.unclearCount < maxUnclearRetries) {
                    ch.unclearCount += 1
                    if (ch.readoutRequired) {
                        // Wait for the single retry readout to finish before opening the fresh 20s window.
                        ch.phase = ApprovalPhase.READING_OUT
                        ch.readoutFinishedAtMs = 0L
                        ch.expiresAtMs = now + voiceTimeoutMs + READOUT_GRACE_MS
                    } else {
                        ch.phase = ApprovalPhase.AWAITING_USER
                        ch.readoutFinishedAtMs = now
                        ch.expiresAtMs = now + voiceTimeoutMs
                    }
                    VoiceTranscriptResult(
                        handled = true,
                        decision = SpokenDecision.UNCLEAR,
                        approved = false,
                        rejectedReason = ApprovalRejectionReason.UNCLEAR_SPEECH,
                        retryRequested = true,
                    )
                } else {
                    // Second unclear answer cancels immediately (never approves).
                    resolveLocked(approved = false, token = null)
                    VoiceTranscriptResult(
                        handled = true,
                        decision = SpokenDecision.UNCLEAR,
                        approved = false,
                        rejectedReason = ApprovalRejectionReason.UNCLEAR_SPEECH,
                        retryRequested = false,
                    )
                }
            }
        }
    }

    /**
     * Atomically consumes a single-use approval token and verifies it matches the exact
     * current action fingerprint and has not expired.
     */
    fun consumeForDispatch(token: ApprovalToken?, currentFingerprint: String): ApprovalRejectionReason =
        synchronized(lock) {
            if (token == null) return@synchronized ApprovalRejectionReason.NO_ACTIVE_CHALLENGE
            val stored = lastIssuedToken
            if (stored == null || stored.challengeId != token.challengeId) {
                return@synchronized ApprovalRejectionReason.ALREADY_CONSUMED
            }
            if (clockMs() > stored.expiresAtMs) {
                lastIssuedToken = null
                return@synchronized ApprovalRejectionReason.EXPIRED
            }
            if (currentFingerprint.isNotBlank() && stored.fingerprint != currentFingerprint) {
                lastIssuedToken = null
                return@synchronized ApprovalRejectionReason.FINGERPRINT_MISMATCH
            }
            // Single-use: immediately wipe token after verifying.
            lastIssuedToken = null
            ApprovalRejectionReason.NONE
        }

    fun cancelActive() = synchronized(lock) {
        if (active != null) {
            resolveLocked(approved = false, token = null)
        }
        lastIssuedToken = null
    }

    private fun resolveLocked(approved: Boolean, token: ApprovalToken?) {
        val ch = active ?: return
        ch.consumed = true
        ch.phase = if (approved) ApprovalPhase.APPROVED else ApprovalPhase.DENIED
        lastIssuedToken = if (approved) token else null
        val cb = onResolveCallback
        onResolveCallback = null
        active = null
        cb?.invoke(approved, token)
    }

    companion object {
        const val VOICE_CONFIRM_TIMEOUT_MS = 20_000L
        const val TAP_CONFIRM_TIMEOUT_MS = 30_000L
        const val READOUT_GRACE_MS = 25_000L
        const val ECHO_GUARD_TAIL_MS = 450L

        private val DENY_WORDS = setOf(
            "deny", "no", "cancel", "stop", "dont", "don't", "wont", "won't", "cant", "can't",
            "reject", "abort", "decline", "nope", "never", "not", "wait", "hold", "ruko",
            "nahi", "nahin", "mat", "band", "mana", "but", "however", "lekin", "par", "magar",
            "नहीं", "नही", "मत", "रुको", "बंद", "मना", "लेकिन", "पर", "मगर",
        )

        private val CONDITION_AND_QUESTION_WORDS = setOf(
            "if", "unless", "when", "after", "before", "until", "provided", "suppose", "except",
            "maybe", "perhaps", "might", "could", "would", "should", "shall", "can",
            "what", "who", "why", "how", "which", "where", "does", "did", "is", "are",
            "huh", "um", "uh", "hmm", "later", "second", "other", "another", "different",
            "change", "edit", "modify", "instead", "check", "first", "me", "say", "said",
            "agar", "jab", "warna", "badlo", "baad", "kya", "kaun", "kyun", "kaise", "kab", "kahan", "konsa",
            "शायद", "पता", "कब", "कौन", "क्या", "क्यों", "कैसे", "अगर", "बाद", "बदलो",
        )

        private val ALLOWED_AFFIRMATION_WORDS = setOf(
            "allow", "send", "yes", "yeah", "yep", "sure", "ok", "okay", "confirm", "approve", "proceed",
            "go", "ahead", "haan", "han", "ha", "ji", "bhej", "bhejdo", "bhejo", "sign", "in",
            "do", "please", "pls", "it", "the", "message", "msg", "this", "that", "kar", "karo",
            "de", "dena", "now", "call", "na", "yaar", "fine", "good", "right", "let's", "lets", "with", "to",
            "अलाउ", "अनुमति", "हाँ", "हां", "भेज", "भेजदो", "भेजो", "दो", "करो", "दें", "जी", "ना", "अब",
        )

        private val ALLOW_TRIGGERS = setOf(
            "allow", "send", "yes", "yeah", "yep", "sure", "confirm", "approve", "proceed",
            "haan", "han", "ha", "bhej", "bhejdo", "bhejo",
            "अलाउ", "अनुमति", "हाँ", "हां", "भेज", "भेजदो", "भेजो",
        )

        fun isLikelyDeny(raw: String): Boolean {
            if (raw.contains('?')) return false
            val cleaned = raw.lowercase(Locale.ROOT)
                .replace(Regex("""[^\p{L}\p{M}\p{N}\s']"""), " ")
                .trim()
            if (cleaned.isEmpty()) return false
            return cleaned.split(Regex("""\s+""")).any { it in DENY_WORDS }
        }

        /**
         * Natural-language strict parser:
         * - Any question mark `?` -> UNCLEAR (never approves).
         * - Any negation / wait / objection word (`no`, `wait`, `but`, `nahi`, `lekin`, `par`, etc.) -> DENY.
         * - Any condition / change / question word (`if`, `unless`, `change`, `what`, `kya`, `agar`, etc.) -> UNCLEAR (never approves).
         * - Accepts natural clear approvals up to 6 words: e.g. "allow", "yes", "send", "haan", "bhej do",
         *   "yes send it", "haan bhej do na", "go ahead", "ok go ahead", "yes sign in".
         * - Special guard: "go" requires "ahead" (so "go away" never approves); "sign" requires "in".
         */
        fun classifySpokenDecision(raw: String): SpokenDecision {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return SpokenDecision.UNCLEAR
            if (trimmed.contains('?')) return SpokenDecision.UNCLEAR

            val cleaned = trimmed.lowercase(Locale.ROOT)
                .replace(Regex("""[^\p{L}\p{M}\p{N}\s']"""), " ")
                .trim()
            if (cleaned.isEmpty()) return SpokenDecision.UNCLEAR
            val words = cleaned.split(Regex("""\s+""")).filter { it.isNotEmpty() }
            if (words.isEmpty()) return SpokenDecision.UNCLEAR

            if (words.any { it in DENY_WORDS }) {
                return SpokenDecision.DENY
            }
            if (words.any { it in CONDITION_AND_QUESTION_WORDS }) {
                return SpokenDecision.UNCLEAR
            }
            if (words.size > 6) {
                return SpokenDecision.UNCLEAR
            }
            if (words.contains("go") && !words.contains("ahead")) {
                return SpokenDecision.UNCLEAR
            }
            if (words.contains("sign") && !words.contains("in")) {
                return SpokenDecision.UNCLEAR
            }
            val hasTrigger = words.any { it in ALLOW_TRIGGERS } || (words.contains("go") && words.contains("ahead"))
            val allAllowed = words.all { it in ALLOWED_AFFIRMATION_WORDS }
            return if (hasTrigger && allAllowed) SpokenDecision.ALLOW else SpokenDecision.UNCLEAR
        }
    }
}
