package com.sarthi.app.ui

import com.sarthi.app.agent.TaskStatus
import com.sarthi.app.agent.TaskUiState
import com.sarthi.app.gemini.LiveConnectionState
import com.sarthi.app.voice.VoiceUiState
import kotlin.math.sqrt

enum class NexTeraVisualState(val label: String) {
    IDLE("Ready"),
    CONNECTING("Connecting…"),
    LISTENING("Listening"),
    THINKING("Thinking…"),
    ACTING("Acting"),
    SPEAKING("Speaking"),
    ERROR("Error"),
}

object AudioLevelCalculator {
    /**
     * Computes normalized RMS level (0f..1f) from little-endian 16-bit signed PCM bytes.
     */
    fun computePcm16Rms(bytes: ByteArray, length: Int = bytes.size): Float {
        val sampleCount = (length / 2).coerceAtLeast(0)
        if (sampleCount == 0) return 0f
        var sumSquares = 0.0
        var i = 0
        while (i + 1 < length) {
            val lo = bytes[i].toInt() and 0xFF
            val hi = bytes[i + 1].toInt()
            val sample = ((hi shl 8) or lo).toShort().toDouble() / 32768.0
            sumSquares += sample * sample
            i += 2
        }
        val rms = sqrt(sumSquares / sampleCount)
        // Boost speech RMS modestly so conversational levels feel expressive.
        return (rms * 3.5).toFloat().coerceIn(0f, 1f)
    }
}

fun resolveVisualState(
    voiceState: VoiceUiState,
    taskState: TaskUiState,
): NexTeraVisualState {
    if (voiceState.connectionState == LiveConnectionState.ERROR || taskState.status == TaskStatus.ERROR) {
        return NexTeraVisualState.ERROR
    }
    if (voiceState.connectionState == LiveConnectionState.CONNECTING ||
        voiceState.connectionState == LiveConnectionState.RECONNECTING
    ) {
        return NexTeraVisualState.CONNECTING
    }
    if (voiceState.isSpeaking) {
        return NexTeraVisualState.SPEAKING
    }
    if (taskState.status == TaskStatus.RUNNING) {
        val latest = taskState.logs.lastOrNull()?.message.orEmpty()
        return if (latest.startsWith("Calling ")) {
            NexTeraVisualState.THINKING
        } else {
            NexTeraVisualState.ACTING
        }
    }
    if (voiceState.isRunning && voiceState.connectionState == LiveConnectionState.CONNECTED) {
        return if (voiceState.isThinking) {
            NexTeraVisualState.THINKING
        } else {
            NexTeraVisualState.LISTENING
        }
    }
    return NexTeraVisualState.IDLE
}
