package com.sarthi.app.safety

import com.sarthi.app.ui.NexTeraVisualState

enum class BubbleMode {
    CHAT,
    FILES,
    RESULT,
    IMAGE,
    APPROVAL,
}

object OrbAnimationPolicy {
    fun shouldAnimate(
        state: NexTeraVisualState,
        isMuted: Boolean,
        isScreenOff: Boolean,
        isReducedMotion: Boolean,
    ): Boolean {
        if (isScreenOff || isReducedMotion) return false
        if (state == NexTeraVisualState.IDLE) return false
        if (isMuted && state == NexTeraVisualState.LISTENING) return false
        return true
    }
}

object BubbleOutsideTouchPolicy {
    /**
     * Tapping outside the expanded bubble collapses it back to the orb —
     * UNLESS a safety or file-read approval is pending, in which case the card
     * MUST remain visible (and tapping outside NEVER approves anything).
     */
    fun shouldCollapseOnOutsideTouch(hasPendingApproval: Boolean): Boolean = !hasPendingApproval
}

data class MorphOffset(
    val deltaX: Float,
    val deltaY: Float,
    val startScaleX: Float,
    val startScaleY: Float,
)

object MorphGeometry {
    /**
     * Computes the starting translation & scale so the expanded bubble morphs
     * smoothly out of the orb's own on-screen center position.
     */
    fun computeFromOrbToBubble(
        orbCenterX: Float,
        orbCenterY: Float,
        orbSizePx: Float,
        bubbleCenterX: Float,
        bubbleCenterY: Float,
        bubbleWidthPx: Float,
        bubbleHeightPx: Float,
    ): MorphOffset {
        val sx = (orbSizePx / bubbleWidthPx.coerceAtLeast(1f)).coerceIn(0.14f, 0.85f)
        val sy = (orbSizePx / bubbleHeightPx.coerceAtLeast(1f)).coerceIn(0.14f, 0.85f)
        return MorphOffset(
            deltaX = orbCenterX - bubbleCenterX,
            deltaY = orbCenterY - bubbleCenterY,
            startScaleX = sx,
            startScaleY = sy,
        )
    }
}
