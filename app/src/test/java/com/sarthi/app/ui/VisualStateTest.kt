package com.sarthi.app.ui

import com.sarthi.app.agent.StepLogKind
import com.sarthi.app.agent.TaskStatus
import com.sarthi.app.agent.TaskStepLog
import com.sarthi.app.agent.TaskUiState
import com.sarthi.app.gemini.LiveConnectionState
import com.sarthi.app.voice.VoiceUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VisualStateTest {

    @Test
    fun mapsAllVoiceAndTaskStates() {
        assertEquals(NexTeraVisualState.IDLE, resolveVisualState(VoiceUiState(), TaskUiState()))
        assertEquals(
            NexTeraVisualState.CONNECTING,
            resolveVisualState(VoiceUiState(isRunning = true, connectionState = LiveConnectionState.CONNECTING), TaskUiState()),
        )
        assertEquals(
            NexTeraVisualState.LISTENING,
            resolveVisualState(VoiceUiState(isRunning = true, connectionState = LiveConnectionState.CONNECTED), TaskUiState()),
        )
        assertEquals(
            NexTeraVisualState.THINKING,
            resolveVisualState(
                VoiceUiState(isRunning = true, connectionState = LiveConnectionState.CONNECTED, isThinking = true),
                TaskUiState(),
            ),
        )
        assertEquals(
            NexTeraVisualState.ACTING,
            resolveVisualState(
                VoiceUiState(),
                TaskUiState(status = TaskStatus.RUNNING, logs = listOf(TaskStepLog(1, StepLogKind.ACTION, "→ Tap #3"))),
            ),
        )
        assertEquals(
            NexTeraVisualState.SPEAKING,
            resolveVisualState(
                VoiceUiState(isRunning = true, connectionState = LiveConnectionState.CONNECTED, isSpeaking = true),
                TaskUiState(),
            ),
        )
        assertEquals(
            NexTeraVisualState.ERROR,
            resolveVisualState(VoiceUiState(connectionState = LiveConnectionState.ERROR), TaskUiState()),
        )
    }

    @Test
    fun computesPcm16RmsWithinBounds() {
        val silence = ByteArray(320)
        assertEquals(0f, AudioLevelCalculator.computePcm16Rms(silence), 0.0001f)

        val loud = ByteArray(320)
        var i = 0
        while (i + 1 < loud.size) {
            // Sample ~ +16384 (0x4000)
            loud[i] = 0x00
            loud[i + 1] = 0x40
            i += 2
        }
        val level = AudioLevelCalculator.computePcm16Rms(loud)
        assertTrue("Expected loud level > 0.5, got $level", level > 0.5f)
        assertTrue("Expected level <= 1.0, got $level", level <= 1.0f)
    }
}
