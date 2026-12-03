package com.vyra.eyetransfer.core.masks

import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Pure mapping from finger travel to edit amounts (no Android types, unit-tested).
 *
 * Every drag is measured as the TOTAL travel since the gesture started and applied to the mask set
 * that existed when it started (see MaskEditorViewModel.fromBase). The result therefore depends only
 * on where the finger is, never on how many events arrived or on edits that were rejected on the
 * way: dragging past the photo edge and back returns the mask exactly to the finger, and a drag that
 * returns to its start leaves the masks bit-for-bit unchanged.
 */
object GestureMapping {
    /** Finger travel (dp) that doubles (or halves) a dimension in the Scale tool. */
    const val SCALE_DP_PER_DOUBLING = 160f
    const val MIN_FACTOR = 0.1f
    const val MAX_FACTOR = 8f

    /** Travel in view pixels -> multiplicative factor. Symmetric: +t and -t give factors whose product is 1. */
    fun scaleFactor(travelPx: Float, pxPerDoubling: Float): Float {
        if (!travelPx.isFinite() || !(pxPerDoubling > 0f)) return 1f
        return 2f.pow(travelPx / pxPerDoubling).coerceIn(MIN_FACTOR, MAX_FACTOR)
    }

    /** View-pixel travel -> image-pixel travel at the current zoom. */
    fun viewToImageDelta(travelViewPx: Float, pixelSize: Float): Float =
        if (pixelSize > 0f && travelViewPx.isFinite()) travelViewPx / pixelSize else 0f

    /** True once the finger has moved farther than [slopPx] from where it went down (taps and pinch starts do not edit). */
    fun passedSlop(downX: Float, downY: Float, x: Float, y: Float, slopPx: Float): Boolean {
        val dx = x - downX
        val dy = y - downY
        return sqrt(dx * dx + dy * dy) > slopPx
    }
}
