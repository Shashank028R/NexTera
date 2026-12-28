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
)

/**
 * Pure-Kotlin gate ensuring live MediaProjection frames are:
 * - Never sent from blocked (banking/UPI/password-manager) apps or password screens.
 * - Sent at most once per second (1 fps).
 * - Sent only when the screen content actually changes.
 * Also tracks exact counters for Phase 14 verification.
 */
class FrameChangeGate(
    private val minIntervalMs: Long = MIN_INTERVAL_MS,
    private val minMeanAbsDiff: Double = MIN_MEAN_ABS_DIFF,
) {
    private var lastSentAtMs: Long = 0L
    private var lastSignature: IntArray? = null
    private var framesSent = 0
    private var framesSkippedUnchanged = 0
    private var framesSkippedBlocked = 0
    private var framesSkippedRateLimit = 0

    @Synchronized
    fun evaluate(
        nowMs: Long,
        signature: IntArray,
        isBlockedApp: Boolean,
        isPasswordScreen: Boolean,
    ): Boolean {
        if (isBlockedApp || isPasswordScreen) {
            framesSkippedBlocked++
            return false
        }
        if (lastSentAtMs > 0L && (nowMs - lastSentAtMs) < minIntervalMs) {
            framesSkippedRateLimit++
            return false
        }
        val prev = lastSignature
        if (prev != null && prev.size == signature.size && prev.isNotEmpty()) {
            var totalDiff = 0L
            for (i in signature.indices) {
                totalDiff += abs(signature[i] - prev[i])
            }
            val meanDiff = totalDiff.toDouble() / signature.size.toDouble()
            if (meanDiff < minMeanAbsDiff) {
                framesSkippedUnchanged++
                return false
            }
        }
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
    )

    @Synchronized
    fun reset() {
        lastSentAtMs = 0L
        lastSignature = null
        framesSent = 0
        framesSkippedUnchanged = 0
        framesSkippedBlocked = 0
        framesSkippedRateLimit = 0
    }

    companion object {
        const val MIN_INTERVAL_MS = 1_000L
        const val MIN_MEAN_ABS_DIFF = 3.5

        fun computeLuminanceSignature(argbPixels: IntArray, sampleCount: Int = 64): IntArray {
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

    fun clear() {
        latestFrameBase64 = null
        _stats.value = ScreenShareStats()
    }
}
