package com.sarthi.app.voice

import java.util.Locale

enum class InterruptionDecision {
    RESUME_AUDIO,
    RESUME_AND_CONTINUE_MODEL,
    HOLD_QUIET,
    HARD_STOP,
}

/**
 * Pure-Kotlin coordinator for:
 * 1. Local barge-in detection during playback with dual echo guard so NexTera's own voice
 *    cannot self-trigger an interruption.
 * 2. The ~1.5 s false-interruption decision window:
 *    - "stop" / "ruko" / "band karo" / "cancel" -> HARD_STOP (NEVER resumes).
 *    - Noise / empty / non-word filler -> RESUME_AUDIO (and continues model if cut off).
 *    - Directed speech or unsure -> HOLD_QUIET so user can say "continue" (never talks over user).
 */
class InterruptionController(
    private val localBargeInMinRms: Float = DEFAULT_LOCAL_BARGE_IN_MIN_RMS,
    private val echoRatioMultiplier: Float = DEFAULT_ECHO_RATIO_MULTIPLIER,
    private val requiredHighFrames: Int = DEFAULT_REQUIRED_HIGH_FRAMES,
    private val outputGraceMs: Long = DEFAULT_OUTPUT_GRACE_MS,
) {
    private var outputStartedAtMs: Long = 0L
    private var lastOutputRms: Float = 0f
    private var lastOutputAtMs: Long = 0L
    private var consecutiveHighFrames: Int = 0
    private var hardStopped: Boolean = false

    fun onOutputStarted(nowMs: Long) {
        if (outputStartedAtMs == 0L) {
            outputStartedAtMs = nowMs
        }
        hardStopped = false
        consecutiveHighFrames = 0
    }

    fun onOutputLevel(level: Float, nowMs: Long) {
        lastOutputRms = level.coerceAtLeast(0f)
        lastOutputAtMs = nowMs
    }

    fun onOutputStopped() {
        outputStartedAtMs = 0L
        lastOutputRms = 0f
        consecutiveHighFrames = 0
    }

    fun markHardStopped() {
        hardStopped = true
        consecutiveHighFrames = 0
    }

    fun isHardStopped(): Boolean = hardStopped

    /**
     * Evaluates one incoming mic frame energy (~30 ms) while playback is active.
     * Returns true ONLY when sustained speech clearly exceeds NexTera's own echo level.
     */
    fun shouldTriggerLocalBargeIn(
        micRms: Float,
        isSpeaking: Boolean,
        nowMs: Long,
    ): Boolean {
        if (!isSpeaking) {
            consecutiveHighFrames = 0
            return false
        }
        if (outputStartedAtMs > 0L && (nowMs - outputStartedAtMs) < outputGraceMs) {
            consecutiveHighFrames = 0
            return false
        }
        val activeOutputRms = if ((nowMs - lastOutputAtMs) <= 350L) lastOutputRms else 0f
        val dynamicThreshold = maxOf(localBargeInMinRms, activeOutputRms * echoRatioMultiplier)
        if (micRms >= dynamicThreshold) {
            consecutiveHighFrames += 1
            if (consecutiveHighFrames >= requiredHighFrames) {
                consecutiveHighFrames = 0
                return true
            }
        } else {
            consecutiveHighFrames = 0
        }
        return false
    }

    /**
     * Classifies what happened during the ~1.5 s decision window after an interruption.
     */
    fun decideAfterWindow(
        transcript: String,
        hadTurnComplete: Boolean,
        hasBufferedAudio: Boolean,
    ): InterruptionDecision {
        if (hardStopped || isStopCommand(transcript)) {
            hardStopped = true
            return InterruptionDecision.HARD_STOP
        }
        if (isNoiseOrNonSpeech(transcript)) {
            return when {
                hasBufferedAudio -> InterruptionDecision.RESUME_AUDIO
                !hadTurnComplete -> InterruptionDecision.RESUME_AND_CONTINUE_MODEL
                else -> InterruptionDecision.HOLD_QUIET
            }
        }
        // Any real words directed at NexTera, TV dialogue with words, or anything unsure:
        // stay quiet so we never talk over the user, letting them say "continue" if they want.
        return InterruptionDecision.HOLD_QUIET
    }

    companion object {
        const val DECISION_WINDOW_MS = 1_500L
        const val DEFAULT_LOCAL_BARGE_IN_MIN_RMS = 0.14f
        const val DEFAULT_ECHO_RATIO_MULTIPLIER = 1.45f
        const val DEFAULT_REQUIRED_HIGH_FRAMES = 3
        const val DEFAULT_OUTPUT_GRACE_MS = 180L

        private val STOP_PHRASES = setOf(
            "stop", "cancel", "ruko", "ruk", "band", "band karo", "chup", "quiet",
            "shut up", "bas", "bas karo", "enough", "nevermind", "never mind",
            "रुक", "रुको", "बंद", "बंद करो", "चुप", "बस", "बस करो",
        )

        private val CONTINUE_PHRASES = setOf(
            "continue", "go on", "keep going", "resume", "carry on",
            "aage bolo", "aage", "phir se", "jaari rakho", "batao aage",
            "आगे बोलो", "जारी रखो", "आगे",
        )

        private val FILLER_TOKENS = setOf(
            "uh", "um", "umm", "hmm", "hm", "ah", "eh", "er", "oh", "shh", "cough", "sigh",
        )

        fun normalize(raw: String): String =
            raw.lowercase(Locale.ROOT)
                .replace(Regex("""\[[^\]]*]"""), " ")
                .replace(Regex("""[^\p{L}\p{M}\p{N}\s']"""), " ")
                .replace(Regex("""\s+"""), " ")
                .trim()

        fun isStopCommand(raw: String): Boolean {
            val norm = normalize(raw)
            if (norm.isEmpty()) return false
            if (norm in STOP_PHRASES) return true
            val words = norm.split(' ')
            return words.size <= 4 && words.any { it == "stop" || it == "ruko" || it == "cancel" || it == "रुको" || it == "बंद" || it == "चुप" }
        }

        fun isContinueCommand(raw: String): Boolean {
            val norm = normalize(raw)
            if (norm.isEmpty()) return false
            return norm in CONTINUE_PHRASES
        }

        fun isNoiseOrNonSpeech(raw: String): Boolean {
            val stripped = raw.trim()
            if (stripped.isEmpty()) return true
            if (Regex("""^\[[^\]]+]$""").matches(stripped)) return true
            val norm = normalize(stripped)
            if (norm.isEmpty()) return true
            val words = norm.split(' ').filter { it.isNotEmpty() }
            return words.all { it in FILLER_TOKENS }
        }
    }
}
