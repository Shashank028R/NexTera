package com.sarthi.app.safety

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase11Test {

    @Test
    fun snapsBubbleToNearestHorizontalEdge() {
        assertEquals(20, FloatingBubbleGeometry.snapToHorizontalEdge(currentX = 120, bubbleWidth = 150, screenWidth = 1080, marginPx = 20))
        assertEquals(910, FloatingBubbleGeometry.snapToHorizontalEdge(currentX = 760, bubbleWidth = 150, screenWidth = 1080, marginPx = 20))
    }

    @Test
    fun detectsBottomDismissZoneAccurately() {
        assertTrue(
            FloatingBubbleGeometry.isInDismissZone(
                bubbleCenterX = 540,
                bubbleCenterY = 2200,
                screenWidth = 1080,
                screenHeight = 2400,
                targetBottomOffsetPx = 220,
                dismissRadiusPx = 180,
            ),
        )
        assertFalse(
            FloatingBubbleGeometry.isInDismissZone(
                bubbleCenterX = 100,
                bubbleCenterY = 800,
                screenWidth = 1080,
                screenHeight = 2400,
                targetBottomOffsetPx = 220,
                dismissRadiusPx = 180,
            ),
        )
    }

    @Test
    fun movesBubbleAwayOnlyWhenOverlappingTapTarget() {
        // Far away -> null (no jump)
        assertNull(
            FloatingBubbleGeometry.chooseNonOverlappingY(
                currentX = 900,
                currentY = 400,
                bubbleWidth = 140,
                bubbleHeight = 140,
                targetLeft = 100,
                targetTop = 1000,
                targetRight = 400,
                targetBottom = 1120,
                minTopPx = 100,
                maxBottomPx = 2200,
                clearancePx = 30,
            ),
        )
        // Directly overlapping -> returns safe non-overlapping Y
        val shifted = FloatingBubbleGeometry.chooseNonOverlappingY(
            currentX = 900,
            currentY = 1000,
            bubbleWidth = 140,
            bubbleHeight = 140,
            targetLeft = 800,
            targetTop = 980,
            targetRight = 1060,
            targetBottom = 1120,
            minTopPx = 100,
            maxBottomPx = 2200,
            clearancePx = 30,
        )
        assertNotNull(shifted)
        assertFalse(
            FloatingBubbleGeometry.rectsOverlap(
                900, shifted!!, 1040, shifted + 140,
                800, 980, 1060, 1120,
            ),
        )
    }
}
