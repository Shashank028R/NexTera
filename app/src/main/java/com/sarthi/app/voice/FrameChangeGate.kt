package com.sarthi.app.voice

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.abs

data class ScreenShareStats(
    val isActive: Boolean = false,
    val isPausedProtected: Boolean = false,
    val framesSent: Int = 0,
    val framesSkippedUnchanged: Int = 0,
    val framesSkippedBlocked: Int = 0,
    val framesSkippedRateLimit: Int = 0,
    val framesFlushedFromPending: Int = 0,
)

/**
 * Pure-Kotlin gate ensuring live MediaProjection frames are:
 * - Never sent from blocked (banking/UPI/password-manager) apps or password screens.
 * - Sent at most once per second (1 fps), with early rate-limit skipping before bitmap work.
 * - Tracked with a `pendingDirty` flag so a change during the 1 s window followed by a STILL
 *   screen still flushes the latest changed frame once the 1 s window opens.
 * - Evaluated on a finer 16×16 (256-cell) grid with localized region change sensitivity.
 */
class FrameChangeGate(
    private val minIntervalMs: Long = MIN_INTERVAL_MS,
    private val minMeanAbsDiff: Double = MIN_MEAN_ABS_DIFF,
    private val minChangedCellDelta: Int = MIN_CHANGED_CELL_DELTA,
    private val minChangedCells: Int = MIN_CHANGED_CELLS,
) {
    private var lastSentAtMs: Long = 0L
    private var lastSignature: IntArray? = null
    private var pendingDirty: Boolean = false
    private var framesSent = 0
    private var framesSkippedUnchanged = 0
    private var framesSkippedBlocked = 0
    private var framesSkippedRateLimit = 0
    private var framesFlushedFromPending = 0

    @Synchronized
    fun remainingCooldownMs(nowMs: Long): Long {
        if (lastSentAtMs <= 0L) return 0L
        return (minIntervalMs - (nowMs - lastSentAtMs)).coerceAtLeast(0L)
    }

    @Synchronized
    fun markPending(nowMs: Long): Long {
        pendingDirty = true
        framesSkippedRateLimit++
        return remainingCooldownMs(nowMs)
    }

    @Synchronized
    fun hasPending(): Boolean = pendingDirty

    @Synchronized
    fun clearPending() {
        pendingDirty = false
    }

    /**
     * Re-checks whether a pending frame should still be flushed now.
     * Clears pending immediately if blocked/password screen.
     */
    @Synchronized
    fun evaluatePendingFlush(
        nowMs: Long,
        signature: IntArray,
        isBlockedApp: Boolean,
        isPasswordScreen: Boolean,
    ): Boolean {
        if (!pendingDirty) return false
        if (isBlockedApp || isPasswordScreen) {
            pendingDirty = false
            framesSkippedBlocked++
            return false
        }
        if (remainingCooldownMs(nowMs) > 0L) {
            return false
        }
        pendingDirty = false
        val send = evaluate(nowMs, signature, isBlockedApp = false, isPasswordScreen = false)
        if (send) framesFlushedFromPending++
        return send
    }

    @Synchronized
    fun evaluate(
        nowMs: Long,
        signature: IntArray,
        isBlockedApp: Boolean,
        isPasswordScreen: Boolean,
    ): Boolean {
        if (isBlockedApp || isPasswordScreen) {
            pendingDirty = false
            framesSkippedBlocked++
            return false
        }
        if (lastSentAtMs > 0L && (nowMs - lastSentAtMs) < minIntervalMs) {
            pendingDirty = true
            framesSkippedRateLimit++
            return false
        }
        val prev = lastSignature
        if (prev != null && prev.size == signature.size && prev.isNotEmpty()) {
            var totalDiff = 0L
            var bigChangedCells = 0
            for (i in signature.indices) {
                val d = abs(signature[i] - prev[i])
                totalDiff += d
                if (d >= minChangedCellDelta) bigChangedCells++
            }
            val meanDiff = totalDiff.toDouble() / signature.size.toDouble()
            if (meanDiff < minMeanAbsDiff && bigChangedCells < minChangedCells) {
                framesSkippedUnchanged++
                return false
            }
        }
        pendingDirty = false
        lastSentAtMs = nowMs
        lastSignature = signature.copyOf()
        framesSent++
        return true
    }

    @Synchronized
    fun snapshot(isActive: Boolean, isPausedProtected: Boolean): ScreenShareStats = ScreenShareStats(
        isActive = isActive,
        isPausedProtected = isPausedProtected,
        framesSent = framesSent,
        framesSkippedUnchanged = framesSkippedUnchanged,
        framesSkippedBlocked = framesSkippedBlocked,
        framesSkippedRateLimit = framesSkippedRateLimit,
        framesFlushedFromPending = framesFlushedFromPending,
    )

    @Synchronized
    fun reset() {
        lastSentAtMs = 0L
        lastSignature = null
        pendingDirty = false
        framesSent = 0
        framesSkippedUnchanged = 0
        framesSkippedBlocked = 0
        framesSkippedRateLimit = 0
        framesFlushedFromPending = 0
    }

    companion object {
        const val MIN_INTERVAL_MS = 1_000L
        const val GRID_SIZE = 16
        const val SIGNATURE_SIZE = GRID_SIZE * GRID_SIZE // 256-cell finer grid (4× finer than 8×8)
        const val MIN_MEAN_ABS_DIFF = 2.5
        const val MIN_CHANGED_CELL_DELTA = 18
        const val MIN_CHANGED_CELLS = 4

        fun computeLuminanceSignature(argbPixels: IntArray, sampleCount: Int = SIGNATURE_SIZE): IntArray {
            if (argbPixels.isEmpty()) return IntArray(0)
            val count = sampleCount.coerceAtMost(argbPixels.size)
            val step = (argbPixels.size / count).coerceAtLeast(1)
            return IntArray(count) { idx ->
                val pixel = argbPixels[(idx * step).coerceAtMost(argbPixels.lastIndex)]
                val r = (pixel shr 16) and 0xFF
                val g = (pixel shr 8) and 0xFF
                val b = pixel and 0xFF
                (r * 299 + g * 587 + b * 114) / 1000
            }
        }
    }
}

object ScreenShareQuestionDetector {
    private val SCREEN_QUESTION_PATTERN = Regex(
        """\b(what(?:'s|\s+is)\s+on\s+(?:my|the)\s+screen|describe\s+(?:my|the|this)\s+screen|read\s+(?:my|the|this)\s+screen|look\s+at\s+(?:my|the|this)\s+screen|see\s+(?:my|the)\s+screen|what\s+do\s+you\s+see|screen\s+par\s+kya\s+hai|screen\s+dekho|kya\s+dikh\s+raha\s+hai)\b""",
        RegexOption.IGNORE_CASE,
    )

    fun isAskingAboutScreen(text: String): Boolean =
        text.isNotBlank() && SCREEN_QUESTION_PATTERN.containsMatchIn(text)
}

object WatchAndGuidePolicy {
    private val READ_ONLY_LIVE_TOOLS = setOf(
        "stop_task",
        "task_status",
        "read_notifications",
        "research_web",
        "search_history",
        "screenshot",
    )

    fun isToolAllowed(toolName: String, watchAndGuideEnabled: Boolean): Boolean =
        if (!watchAndGuideEnabled) true else toolName in READ_ONLY_LIVE_TOOLS
}

object ScreenShareStateHolder {
    private val _stats = MutableStateFlow(ScreenShareStats())
    val stats: StateFlow<ScreenShareStats> = _stats.asStateFlow()

    @Volatile
    var latestFrameBase64: String? = null

    fun update(stats: ScreenShareStats) {
        _stats.value = stats
    }

    fun clearLatestFrame() {
        latestFrameBase64 = null
    }

    fun clear() {
        latestFrameBase64 = null
        _stats.value = ScreenShareStats()
    }
}
