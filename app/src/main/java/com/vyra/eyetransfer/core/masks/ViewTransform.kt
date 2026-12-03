package com.vyra.eyetransfer.core.masks

import com.vyra.eyetransfer.domain.masks.Pt

/**
 * Maps image PIXELS (oriented photo) to view pixels for a photo drawn with ContentScale.Fit inside a
 * [boxWidth] x [boxHeight] box, then zoomed by [scale] around the box centre and shifted by
 * ([offsetX], [offsetY]) - the same layering as a graphicsLayer with default transform origin.
 * Pure, so the mapping is unit-tested without a device.
 */
data class ViewTransform(
    val imageWidth: Int,
    val imageHeight: Int,
    val boxWidth: Float,
    val boxHeight: Float,
    val scale: Float = 1f,
    val offsetX: Float = 0f,
    val offsetY: Float = 0f
) {
    init {
        require(imageWidth > 0 && imageHeight > 0) { "image size must be positive" }
        require(boxWidth > 0f && boxHeight > 0f) { "box size must be positive" }
        require(scale > 0f) { "scale must be positive" }
    }

    private val fit: Float = minOf(boxWidth / imageWidth, boxHeight / imageHeight)
    private val fitLeft: Float = (boxWidth - imageWidth * fit) / 2f
    private val fitTop: Float = (boxHeight - imageHeight * fit) / 2f

    /** View pixels covered by one image pixel at the current zoom. */
    val pixelSize: Float get() = fit * scale

    fun toView(x: Float, y: Float): Pt {
        val cx = boxWidth / 2f
        val cy = boxHeight / 2f
        val fx = fitLeft + x * fit
        val fy = fitTop + y * fit
        return Pt(cx + (fx - cx) * scale + offsetX, cy + (fy - cy) * scale + offsetY)
    }

    fun toImage(vx: Float, vy: Float): Pt {
        val cx = boxWidth / 2f
        val cy = boxHeight / 2f
        val fx = cx + (vx - offsetX - cx) / scale
        val fy = cy + (vy - offsetY - cy) / scale
        return Pt((fx - fitLeft) / fit, (fy - fitTop) / fit)
    }
}
