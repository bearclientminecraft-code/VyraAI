package com.vyra.eyetransfer.domain.occlusion

import com.vyra.eyetransfer.domain.transfer.PixelRect
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * Probability (0..1) that something lies IN FRONT of the face (hand, fingers, object), on a coarse
 * grid covering [rect] (frame pixels). Outside [rect] the value is 0 (no occluder detected there).
 */
class OcclusionMask(val rect: PixelRect, val cols: Int, val rows: Int, val values: FloatArray) {
    init { require(cols >= 1 && rows >= 1 && values.size == cols * rows) }

    /** Bilinear sample at frame pixel (x, y). */
    fun at(x: Double, y: Double): Double {
        if (x < rect.left || y < rect.top || x > rect.right || y > rect.bottom) return 0.0
        val gx = ((x - rect.left) / max(1, rect.width) * cols - 0.5).coerceIn(0.0, cols - 1.0)
        val gy = ((y - rect.top) / max(1, rect.height) * rows - 0.5).coerceIn(0.0, rows - 1.0)
        val x0 = floor(gx).toInt(); val y0 = floor(gy).toInt()
        val x1 = min(x0 + 1, cols - 1); val y1 = min(y0 + 1, rows - 1)
        val fx = gx - x0; val fy = gy - y0
        val a = values[y0 * cols + x0] * (1 - fx) + values[y0 * cols + x1] * fx
        val b = values[y1 * cols + x0] * (1 - fx) + values[y1 * cols + x1] * fx
        return (a * (1 - fy) + b * fy).coerceIn(0.0, 1.0)
    }

    /** Mean occlusion over the points of [region] (e.g. the eye opening); 0..1. */
    fun coverage(points: List<com.vyra.eyetransfer.domain.transfer.Vec2>): Double =
        if (points.isEmpty()) 0.0 else points.sumOf { at(it.x, it.y) } / points.size

    companion object {
        /**
         * Combines the two real detectors: a segmentation model (probabilities of "body skin / clothes",
         * i.e. hands and arms, and of "face skin") and the hand landmark hull. Inside the hand hull a
         * pixel counts as occluded unless the segmenter is confident it is face skin (gaps between
         * fingers); outside the hull only the segmenter decides.
         */
        fun combine(segOccluder: Float, segFace: Float, insideHandHull: Float): Float =
            max(segOccluder, insideHandHull * (1f - segFace)).coerceIn(0f, 1f)
    }
}

/**
 * Temporal behaviour of the mask: an occluder that appears is used at once (a hand must never be
 * painted over, not even for one frame); one that disappears fades out over [releaseUs] so a
 * flickering segmentation does not make the eyes flicker. Uses real timestamps.
 */
class OcclusionTemporalFilter(private val releaseUs: Long = 80_000L) {
    private var last: OcclusionMask? = null
    private var lastUs = Long.MIN_VALUE

    fun reset() { last = null; lastUs = Long.MIN_VALUE }

    fun update(mask: OcclusionMask?, timeUs: Long): OcclusionMask? {
        val prev = last
        val dt = if (lastUs == Long.MIN_VALUE) 0L else (timeUs - lastUs).coerceAtLeast(0)
        lastUs = timeUs
        val decay = exp(-dt.toDouble() / releaseUs).toFloat()
        val out = when {
            mask == null && prev == null -> null
            mask == null -> OcclusionMask(prev!!.rect, prev.cols, prev.rows, FloatArray(prev.values.size) { prev.values[it] * decay })
            prev == null -> mask
            else -> OcclusionMask(mask.rect, mask.cols, mask.rows, FloatArray(mask.values.size) { i ->
                val r = mask.rect
                val gx = (i % mask.cols + 0.5) / mask.cols * r.width + r.left
                val gy = (i / mask.cols + 0.5) / mask.rows * r.height + r.top
                max(mask.values[i], (prev.at(gx, gy) * decay).toFloat())
            })
        }
        last = out?.takeIf { m -> m.values.any { it > 0.01f } }
        return last
    }
}

/**
 * Final compositing order: original frame, transferred eye where it is visible, occluders on top.
 * A pixel takes the transferred value only when neither its own position nor the position its
 * new content was sampled from (the warp source) is covered; so hand pixels are never pulled into
 * the eye either. [orig] and [rendered] are the same ROI patch (ARGB).
 */
object OcclusionComposer {
    fun compose(
        rect: PixelRect, orig: IntArray, rendered: IntArray, mask: OcclusionMask?,
        source: ((Double, Double) -> com.vyra.eyetransfer.domain.transfer.Vec2)?
    ): Int {
        if (mask == null) return 0
        var protected = 0
        val w = rect.width
        for (j in 0 until rect.height) {
            val y = rect.top + j + 0.5
            for (i in 0 until w) {
                val x = rect.left + i + 0.5
                val k = j * w + i
                if (orig[k] == rendered[k]) continue
                var occ = mask.at(x, y)
                if (source != null) { val s = source(x, y); occ = max(occ, mask.at(s.x, s.y)) }
                if (occ <= 0.02) continue
                val v = (1.0 - occ).coerceIn(0.0, 1.0)
                rendered[k] = mix(orig[k], rendered[k], v)
                protected++
            }
        }
        return protected
    }

    fun mix(a: Int, b: Int, t: Double): Int {
        fun ch(sh: Int) = (((a ushr sh) and 0xFF) + (((b ushr sh) and 0xFF) - ((a ushr sh) and 0xFF)) * t).toInt().coerceIn(0, 255)
        return (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }
}

/** Real detector (segmentation model + hand landmarks on Android); null result = nothing found. */
interface OcclusionDetector : AutoCloseable {
    /** [region]: frame area around both eyes that must be checked. */
    fun detect(argb: IntArray, width: Int, height: Int, region: PixelRect, timeUs: Long): OcclusionMask?
}
