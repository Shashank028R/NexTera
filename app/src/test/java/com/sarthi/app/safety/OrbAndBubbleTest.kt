package com.sarthi.app.safety

import com.sarthi.app.ui.NexTeraVisualState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OrbAndBubbleTest {

    @Test
    fun orbAnimationPolicyStopsOnIdleScreenOffReducedMotionAndMutedListening() {
        assertFalse(OrbAnimationPolicy.shouldAnimate(NexTeraVisualState.IDLE, isMuted = false, isScreenOff = false, isReducedMotion = false))
        assertFalse(OrbAnimationPolicy.shouldAnimate(NexTeraVisualState.SPEAKING, isMuted = false, isScreenOff = true, isReducedMotion = false))
        assertFalse(OrbAnimationPolicy.shouldAnimate(NexTeraVisualState.SPEAKING, isMuted = false, isScreenOff = false, isReducedMotion = true))
        assertFalse(OrbAnimationPolicy.shouldAnimate(NexTeraVisualState.LISTENING, isMuted = true, isScreenOff = false, isReducedMotion = false))

        assertTrue(OrbAnimationPolicy.shouldAnimate(NexTeraVisualState.LISTENING, isMuted = false, isScreenOff = false, isReducedMotion = false))
        assertTrue(OrbAnimationPolicy.shouldAnimate(NexTeraVisualState.THINKING, isMuted = true, isScreenOff = false, isReducedMotion = false))
        assertTrue(OrbAnimationPolicy.shouldAnimate(NexTeraVisualState.SPEAKING, isMuted = false, isScreenOff = false, isReducedMotion = false))
        assertTrue(OrbAnimationPolicy.shouldAnimate(NexTeraVisualState.ACTING, isMuted = false, isScreenOff = false, isReducedMotion = false))
        assertTrue(OrbAnimationPolicy.shouldAnimate(NexTeraVisualState.ERROR, isMuted = false, isScreenOff = false, isReducedMotion = false))
    }

    @Test
    fun outsideTouchNeverCollapsesWhenApprovalIsPending() {
        assertTrue(BubbleOutsideTouchPolicy.shouldCollapseOnOutsideTouch(hasPendingApproval = false))
        assertFalse(BubbleOutsideTouchPolicy.shouldCollapseOnOutsideTouch(hasPendingApproval = true))
    }

    @Test
    fun morphGeometryStartsAtOrbCenter() {
        val offset = MorphGeometry.computeFromOrbToBubble(
            orbCenterX = 980f,
            orbCenterY = 1400f,
            orbSizePx = 180f,
            bubbleCenterX = 540f,
            bubbleCenterY = 1900f,
            bubbleWidthPx = 900f,
            bubbleHeightPx = 600f,
        )
        assertEquals(440f, offset.deltaX, 0.01f)
        assertEquals(-500f, offset.deltaY, 0.01f)
        assertEquals(0.20f, offset.startScaleX, 0.01f)
        assertEquals(0.30f, offset.startScaleY, 0.01f)
    }
}
