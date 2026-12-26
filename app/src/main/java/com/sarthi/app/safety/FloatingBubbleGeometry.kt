package com.sarthi.app.safety

import kotlin.math.hypot

/**
 * Pure-Kotlin geometry helpers for the Phase 11 draggable floating bubble:
 * edge snapping, bottom dismiss-target hit detection, and tap-target avoidance.
 */
object FloatingBubbleGeometry {

    fun snapToHorizontalEdge(
        currentX: Int,
        bubbleWidth: Int,
        screenWidth: Int,
        marginPx: Int,
    ): Int {
        val maxLeft = (screenWidth - bubbleWidth - marginPx).coerceAtLeast(marginPx)
        val centerX = currentX + bubbleWidth / 2
        return if (centerX < screenWidth / 2) marginPx else maxLeft
    }

    fun isInDismissZone(
        bubbleCenterX: Int,
        bubbleCenterY: Int,
        screenWidth: Int,
        screenHeight: Int,
        targetBottomOffsetPx: Int,
        dismissRadiusPx: Int,
    ): Boolean {
        val targetX = screenWidth / 2
        val targetY = screenHeight - targetBottomOffsetPx
        return hypot(
            (bubbleCenterX - targetX).toDouble(),
            (bubbleCenterY - targetY).toDouble(),
        ) <= dismissRadiusPx
    }

    fun rectsOverlap(
        left1: Int,
        top1: Int,
        right1: Int,
        bottom1: Int,
        left2: Int,
        top2: Int,
        right2: Int,
        bottom2: Int,
    ): Boolean = left1 < right2 && right1 > left2 && top1 < bottom2 && bottom1 > top2

    /**
     * Returns a new Y coordinate if the bubble overlaps [targetTop]..[targetBottom],
     * keeping the bubble safely inside [minTopPx]..[maxBottomPx - bubbleHeight].
     */
    fun chooseNonOverlappingY(
        currentX: Int,
        currentY: Int,
        bubbleWidth: Int,
        bubbleHeight: Int,
        targetLeft: Int,
        targetTop: Int,
        targetRight: Int,
        targetBottom: Int,
        minTopPx: Int,
        maxBottomPx: Int,
        clearancePx: Int,
    ): Int? {
        val overlaps = rectsOverlap(
            currentX,
            currentY,
            currentX + bubbleWidth,
            currentY + bubbleHeight,
            targetLeft - clearancePx,
            targetTop - clearancePx,
            targetRight + clearancePx,
            targetBottom + clearancePx,
        )
        if (!overlaps) return null

        val maxTop = (maxBottomPx - bubbleHeight).coerceAtLeast(minTopPx)
        val aboveY = targetTop - bubbleHeight - clearancePx
        if (aboveY >= minTopPx) return aboveY.coerceAtMost(maxTop)

        val belowY = targetBottom + clearancePx
        if (belowY <= maxTop) return belowY

        // Fallback to whichever extreme is farther from the target center.
        val targetMid = (targetTop + targetBottom) / 2
        return if (targetMid > (minTopPx + maxTop) / 2) minTopPx else maxTop
    }
}
