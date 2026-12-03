package com.vyra.eyetransfer.core.geometry

import com.vyra.eyetransfer.domain.analysis.PointF2
import kotlin.math.abs
import kotlin.math.min

data class RectF2(val left: Float, val top: Float, val width: Float, val height: Float) {
    val right: Float get() = left + width
    val bottom: Float get() = top + height
}

/**
 * Coordinate conversions between the three spaces used for detection:
 *  1. normalized (0..1) coordinates of the orientation-corrected photo (what the detector returns and
 *     what is stored),
 *  2. pixels of any bitmap of that photo (full size, analysis bitmap, preview),
 *  3. view pixels where the photo is drawn with "fit" scaling (letter-/pillarboxed).
 */
object Coordinates {
    fun toPixels(p: PointF2, width: Int, height: Int): PointF2 = PointF2(p.x * width, p.y * height)

    fun toNormalized(xPx: Float, yPx: Float, width: Int, height: Int): PointF2 =
        PointF2(xPx / width, yPx / height)

    /** Re-expresses a pixel position of one bitmap of the photo in another bitmap of the same photo. */
    fun rescale(xPx: Float, yPx: Float, fromW: Int, fromH: Int, toW: Int, toH: Int): PointF2 =
        toPixels(toNormalized(xPx, yPx, fromW, fromH), toW, toH)

    /**
     * Safety net for EXIF handling: a bitmap decoded for analysis must have the shape of the
     * oriented photo (down-sampling only changes the size by rounding). A rotated bitmap, whose
     * width and height are swapped, fails this check.
     */
    fun aspectMatches(bitmapW: Int, bitmapH: Int, imageW: Int, imageH: Int): Boolean {
        if (bitmapW <= 0 || bitmapH <= 0 || imageW <= 0 || imageH <= 0) return false
        val a = bitmapW.toDouble() / bitmapH
        val b = imageW.toDouble() / imageH
        val tolerance = maxOf(0.01, 2.0 / min(bitmapW, bitmapH))
        return abs(a - b) / b <= tolerance
    }

    /** The rectangle a [imageW] x [imageH] image occupies inside a view with `ContentScale.Fit`. */
    fun fit(viewW: Float, viewH: Float, imageW: Int, imageH: Int): RectF2 {
        if (viewW <= 0f || viewH <= 0f || imageW <= 0 || imageH <= 0) return RectF2(0f, 0f, 0f, 0f)
        val scale = min(viewW / imageW, viewH / imageH)
        val w = imageW * scale
        val h = imageH * scale
        return RectF2((viewW - w) / 2f, (viewH - h) / 2f, w, h)
    }

    fun imageToView(p: PointF2, fit: RectF2): PointF2 = PointF2(fit.left + p.x * fit.width, fit.top + p.y * fit.height)

    fun viewToImage(x: Float, y: Float, fit: RectF2): PointF2 =
        PointF2((x - fit.left) / fit.width, (y - fit.top) / fit.height)
}
