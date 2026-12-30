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

    @Test
    fun changeDuringRateLimitFollowedByStillScreenFlushesLatestFrameOnceCooldownOpens() {
        val gate = FrameChangeGate(minIntervalMs = 1_000L, minMeanAbsDiff = 2.5)
        val screenA = IntArray(FrameChangeGate.SIGNATURE_SIZE) { 40 }
        val screenB = IntArray(FrameChangeGate.SIGNATURE_SIZE) { 120 }

        // Frame A sent at t=1000ms
        assertTrue(gate.evaluate(1_000L, screenA, isBlockedApp = false, isPasswordScreen = false))

        // Change B arrives at t=1300ms (inside 1s limit) -> skipped early & marked pending
        val waitMs = gate.markPending(1_300L)
        assertEquals(700L, waitMs)
        assertTrue(gate.hasPending())

        // Still before 1s -> flush refuses to send yet
        assertFalse(gate.evaluatePendingFlush(1_800L, screenB, isBlockedApp = false, isPasswordScreen = false))
        assertTrue(gate.hasPending())

        // Screen goes STILL — delayed flush fires at t=2000ms and sends latest changed frame B!
        assertTrue(gate.evaluatePendingFlush(2_000L, screenB, isBlockedApp = false, isPasswordScreen = false))
        assertFalse(gate.hasPending())

        // Subsequent unchanged frame at t=3200ms is skipped cleanly
        assertFalse(gate.evaluate(3_200L, screenB, isBlockedApp = false, isPasswordScreen = false))

        val stats = gate.snapshot(isActive = true, isPausedProtected = false)
        assertEquals(2, stats.framesSent)
        assertEquals(1, stats.framesFlushedFromPending)
        assertEquals(1, stats.framesSkippedRateLimit)
        assertEquals(1, stats.framesSkippedUnchanged)
    }

    @Test
    fun pendingFrameDiscardedImmediatelyIfBlockedOrPasswordScreenAppears() {
        val gate = FrameChangeGate(minIntervalMs = 1_000L)
        val screenA = IntArray(FrameChangeGate.SIGNATURE_SIZE) { 40 }
        val screenB = IntArray(FrameChangeGate.SIGNATURE_SIZE) { 200 }

        assertTrue(gate.evaluate(1_000L, screenA, isBlockedApp = false, isPasswordScreen = false))
        gate.markPending(1_200L)
        assertTrue(gate.hasPending())

        // Password screen appears before delayed flush -> frame discarded & pending cleared!
        assertFalse(gate.evaluatePendingFlush(2_100L, screenB, isBlockedApp = false, isPasswordScreen = true))
        assertFalse(gate.hasPending())
        assertEquals(1, gate.snapshot(isActive = true, isPausedProtected = true).framesSkippedBlocked)
    }

    @Test
    fun finerGridDetectsLocalizedSmallRegionChange() {
        val gate = FrameChangeGate(
            minIntervalMs = 1_000L,
            minMeanAbsDiff = 2.5,
            minChangedCellDelta = 18,
            minChangedCells = 4,
        )
        val base = IntArray(FrameChangeGate.SIGNATURE_SIZE) { 100 }
        val smallToggle = base.copyOf()
        // Only 5 out of 256 cells change by 30 (mean diff = 150/256 = 0.58 < 2.5!)
        for (i in 0 until 5) smallToggle[i] = 130

        assertTrue(gate.evaluate(1_000L, base, isBlockedApp = false, isPasswordScreen = false))
        assertTrue(
            "Localized toggle/toast change must still trigger send on 16x16 grid",
            gate.evaluate(2_100L, smallToggle, isBlockedApp = false, isPasswordScreen = false),
        )
    }

    @Test
    fun detectsScreenQuestionsInEnglishAndHinglish() {
        assertTrue(ScreenShareQuestionDetector.isAskingAboutScreen("What's on my screen right now?"))
        assertTrue(ScreenShareQuestionDetector.isAskingAboutScreen("Describe this screen"))
        assertTrue(ScreenShareQuestionDetector.isAskingAboutScreen("screen par kya hai"))
        assertTrue(ScreenShareQuestionDetector.isAskingAboutScreen("kya dikh raha hai"))
        assertFalse(ScreenShareQuestionDetector.isAskingAboutScreen("Call Rahul on speaker"))
    }
}
