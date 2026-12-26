package com.sarthi.app.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase14Test {

    @Test
    fun frameGateBlocksProtectedAppsAndPasswordScreens() {
        val gate = FrameChangeGate()
        val sig = IntArray(64) { 100 }
        assertFalse(gate.evaluate(1_000L, sig, isBlockedApp = true, isPasswordScreen = false))
        assertFalse(gate.evaluate(3_000L, sig, isBlockedApp = false, isPasswordScreen = true))

        val stats = gate.snapshot(isActive = true, isPausedProtected = true)
        assertEquals(0, stats.framesSent)
        assertEquals(2, stats.framesSkippedBlocked)
    }

    @Test
    fun frameGateEnforcesOneFpsAndSkipsUnchangedFrames() {
        val gate = FrameChangeGate(minIntervalMs = 1_000L, minMeanAbsDiff = 3.5)
        val screenA = IntArray(64) { 50 }
        val screenASame = IntArray(64) { 51 }
        val screenB = IntArray(64) { 180 }

        assertTrue(gate.evaluate(1_000L, screenA, isBlockedApp = false, isPasswordScreen = false))
        // Too soon (< 1s)
        assertFalse(gate.evaluate(1_500L, screenB, isBlockedApp = false, isPasswordScreen = false))
        // Changed enough? No (diff = 1.0 < 3.5)
        assertFalse(gate.evaluate(2_500L, screenASame, isBlockedApp = false, isPasswordScreen = false))
        // Real change after >= 1s
        assertTrue(gate.evaluate(3_500L, screenB, isBlockedApp = false, isPasswordScreen = false))

        val stats = gate.snapshot(isActive = true, isPausedProtected = false)
        assertEquals(2, stats.framesSent)
        assertEquals(1, stats.framesSkippedRateLimit)
        assertEquals(1, stats.framesSkippedUnchanged)
        assertEquals(0, stats.framesSkippedBlocked)
    }

    @Test
    fun watchAndGuidePolicyBlocksMutatingTools() {
        assertFalse(WatchAndGuidePolicy.isToolAllowed("start_task", watchAndGuideEnabled = true))
        assertFalse(WatchAndGuidePolicy.isToolAllowed("open_app", watchAndGuideEnabled = true))
        assertFalse(WatchAndGuidePolicy.isToolAllowed("call_contact", watchAndGuideEnabled = true))
        assertTrue(WatchAndGuidePolicy.isToolAllowed("screenshot", watchAndGuideEnabled = true))
        assertTrue(WatchAndGuidePolicy.isToolAllowed("research_web", watchAndGuideEnabled = true))
        assertTrue(WatchAndGuidePolicy.isToolAllowed("start_task", watchAndGuideEnabled = false))
    }
}
