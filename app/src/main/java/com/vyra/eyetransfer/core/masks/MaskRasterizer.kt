package com.vyra.eyetransfer.core.masks

import com.vyra.eyetransfer.domain.masks.Pt
import com.vyra.eyetransfer.domain.masks.AlphaLayer
import com.vyra.eyetransfer.domain.masks.ClosedShape
import com.vyra.eyetransfer.domain.masks.EyeLayer
import com.vyra.eyetransfer.domain.masks.EyeMask
import com.vyra.eyetransfer.domain.masks.IntRect
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Turns outlines into 8-bit anti-aliased coverage masks (pure JVM).
 *
 * Every layer is derived from the SIGNED DISTANCE of each pixel centre to the sampled outline
 * (negative inside). A layer "grown by g" is simply coverage(g - distance), so lids and the
 * surround are true offsets of the outline, never rectangles, and the edge ramp is [softness] px wide.
 * Cost is pixels x edges; one pass produces all eye layers.
 */
object MaskRasterizer {

    /** Eye width = bounds width of the sampled opening; ratios in [EyeMask.params] refer to it. */
    fun eyeWidth(opening: ClosedShape): Float = Geometry.bounds(Geometry.sampleClosed(opening.points)).width

    /** All five eye layers over one shared rectangle, each cropped to its non-empty content (null if empty). */
    fun eyeLayers(eye: EyeMask, imageWidth: Int, imageHeight: Int): Map<EyeLayer, AlphaLayer?> {
        val poly = Geometry.sampleClosed(eye.opening.points)
        val width = Geometry.bounds(poly).width
        val soft = max(eye.params.edgeSoftnessPx, 0.5f)
        val lid = eye.params.lidBandRatio * width
        val surround = eye.params.surroundRatio * width
        // The surround must always contain the lid band (both are user-adjustable), so it never reaches less than the lids.
        val surroundReach = max(surround, lid)
        val reach = surroundReach + soft + 1f
        val b = Geometry.bounds(poly)
        val rect = clampRect(
            floor(b.left - reach).toInt(), floor(b.top - reach).toInt(),
            ceil(b.right + reach).toInt(), ceil(b.bottom + reach).toInt(), imageWidth, imageHeight
        )
        if (rect.isEmpty) return EyeLayer.entries.associateWith { null }

        val size = Math.multiplyExact(rect.width, rect.height)
        val opening = ByteArray(size)
        val iris = ByteArray(size)
        val pupil = ByteArray(size)
        val lids = ByteArray(size)
        val around = ByteArray(size)

        val edges = Edges(poly)
        var o = 0
        for (y in rect.top until rect.bottom) {
            val py = y + 0.5f
            for (x in rect.left until rect.right) {
                val px = x + 0.5f
                val sd = edges.signedDistance(px, py)
                val cOpen = coverage(-sd, soft)
                val cIris = min(cOpen, circleCoverage(px, py, eye.iris.center, eye.iris.radius, soft))
                val cPupil = min(cIris, circleCoverage(px, py, eye.pupil.center, eye.pupil.radius, soft))
                val cLidOuter = coverage(lid - sd, soft)
                opening[o] = toByte(cOpen)
                iris[o] = toByte(cIris)
                pupil[o] = toByte(cPupil)
                lids[o] = toByte(max(0f, cLidOuter - cOpen))
                around[o] = toByte(coverage(surroundReach - sd, soft))
                o++
            }
        }
        return mapOf(
            EyeLayer.OPENING to crop(rect, opening),
            EyeLayer.IRIS to crop(rect, iris),
            EyeLayer.PUPIL to crop(rect, pupil),
            EyeLayer.EYELIDS to crop(rect, lids),
            EyeLayer.SURROUND to crop(rect, around)
        )
    }

    /** Brow or nose-bridge outline as one mask (null if it has no visible pixels). */
    fun shapeLayer(shape: ClosedShape, imageWidth: Int, imageHeight: Int, softnessPx: Float = 1f): AlphaLayer? {
        val poly = Geometry.sampleClosed(shape.points)
        val soft = max(softnessPx, 0.5f)
        val b = Geometry.bounds(poly)
        val reach = soft + 1f
        val rect = clampRect(
            floor(b.left - reach).toInt(), floor(b.top - reach).toInt(),
            ceil(b.right + reach).toInt(), ceil(b.bottom + reach).toInt(), imageWidth, imageHeight
        )
        if (rect.isEmpty) return null
        val data = ByteArray(Math.multiplyExact(rect.width, rect.height))
        val edges = Edges(poly)
        var o = 0
        for (y in rect.top until rect.bottom) {
            val py = y + 0.5f
            for (x in rect.left until rect.right) {
                data[o++] = toByte(coverage(-edges.signedDistance(x + 0.5f, py), soft))
            }
        }
        return crop(rect, data)
    }

    /** Coverage ramp of width [soft] centred on 0: 0.5 exactly on the boundary. */
    internal fun coverage(insideDepth: Float, soft: Float): Float = (insideDepth / soft + 0.5f).coerceIn(0f, 1f)

    private fun circleCoverage(px: Float, py: Float, c: Pt, r: Float, soft: Float): Float {
        val dx = px - c.x
        val dy = py - c.y
        return coverage(r - sqrt(dx * dx + dy * dy), soft)
    }

    private fun toByte(v: Float): Byte = (v.coerceIn(0f, 1f) * 255f + 0.5f).toInt().toByte()

    private fun clampRect(l: Int, t: Int, r: Int, b: Int, w: Int, h: Int) =
        IntRect(max(l, 0), max(t, 0), min(r, w), min(b, h))

    /** Tight crop to non-zero pixels; null when everything is zero. */
    internal fun crop(rect: IntRect, data: ByteArray): AlphaLayer? {
        var minX = Int.MAX_VALUE; var minY = Int.MAX_VALUE; var maxX = -1; var maxY = -1
        val w = rect.width
        for (y in 0 until rect.height) {
            val row = y * w
            for (x in 0 until w) {
                if (data[row + x].toInt() != 0) {
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                    if (y < minY) minY = y
                    if (y > maxY) maxY = y
                }
            }
        }
        if (maxX < 0) return null
        val cw = maxX - minX + 1
        val ch = maxY - minY + 1
        val out = ByteArray(cw * ch)
        for (y in 0 until ch) System.arraycopy(data, (minY + y) * w + minX, out, y * cw, cw)
        return AlphaLayer(IntRect(rect.left + minX, rect.top + minY, rect.left + minX + cw, rect.top + minY + ch), out)
    }

    /** Edge list of a closed polyline with signed distance (negative inside, even-odd rule). */
    private class Edges(poly: List<Pt>) {
        private val n = poly.size
        private val ax = FloatArray(n) { poly[it].x }
        private val ay = FloatArray(n) { poly[it].y }
        private val bx = FloatArray(n) { poly[(it + 1) % n].x }
        private val by = FloatArray(n) { poly[(it + 1) % n].y }

        fun signedDistance(px: Float, py: Float): Float {
            var best = Float.MAX_VALUE
            var inside = false
            for (k in 0 until n) {
                val x1 = ax[k]; val y1 = ay[k]; val x2 = bx[k]; val y2 = by[k]
                val ex = x2 - x1
                val ey = y2 - y1
                val len2 = ex * ex + ey * ey
                var t = if (len2 > 0f) ((px - x1) * ex + (py - y1) * ey) / len2 else 0f
                if (t < 0f) t = 0f else if (t > 1f) t = 1f
                val dx = px - (x1 + t * ex)
                val dy = py - (y1 + t * ey)
                val d2 = dx * dx + dy * dy
                if (d2 < best) best = d2
                if ((y1 > py) != (y2 > py) && px < (x2 - x1) * (py - y1) / (y2 - y1) + x1) inside = !inside
            }
            val d = sqrt(best)
            return if (inside) -d else d
        }
    }
}
