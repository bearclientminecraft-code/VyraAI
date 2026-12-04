package com.vyra.eyetransfer.domain.appearance

import com.vyra.eyetransfer.domain.analysis.EyeSide
import com.vyra.eyetransfer.domain.eyeanalysis.FaceFrame
import com.vyra.eyetransfer.domain.transfer.Blur
import com.vyra.eyetransfer.domain.transfer.EyeGeometryPx
import com.vyra.eyetransfer.domain.transfer.PixelPatch
import com.vyra.eyetransfer.domain.transfer.PixelRect
import com.vyra.eyetransfer.domain.transfer.Vec2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** One brow: upper and lower edge, 5 points each, outer end → inner end (head). */
class BrowGeometry(val side: EyeSide, val upper: List<Vec2>, val lower: List<Vec2>) {
    init { require(upper.size == 5 && lower.size == 5) }

    val polygon: List<Vec2> get() = upper + lower.reversed()
    /** Mean distance between the two edges (brow thickness), pixels. */
    val thickness: Double get() = upper.zip(lower) { a, b -> a.distanceTo(b) }.average()
    val length: Double get() = ((upper[0] + lower[0]) * 0.5).distanceTo((upper[4] + lower[4]) * 0.5)
    val head: Vec2 get() = (upper[4] + lower[4]) * 0.5
    val tail: Vec2 get() = (upper[0] + lower[0]) * 0.5

    fun map(f: (Vec2) -> Vec2) = BrowGeometry(side, upper.map(f), lower.map(f))

    /** Mesh: brow body (level 0 inside) and a ring at [margin] px around it (level 1), same topology for every brow. */
    fun mesh(margin: Double): AnatomyMesh {
        val p = polygon
        val nrm = Shapes.outwardNormals(p, 1)
        val ring = p.indices.map { p[it] + nrm[it] * margin }
        val verts = p + ring
        val n = p.size
        val level = DoubleArray(2 * n) { if (it < n) 0.0 else 2.0 }
        val up = DoubleArray(2 * n) { if (it % n < 5) 1.0 else 0.0 }
        val t = ArrayList<Int>(); val r = ArrayList<MeshRegion>()
        for (i in 0 until 4) { t += listOf(i, i + 1, 8 - i); r += MeshRegion.BROW; t += listOf(i, 8 - i, 9 - i); r += MeshRegion.BROW }
        for (k in 0 until n) { val m = (k + 1) % n; t += listOf(k, m, n + m); r += MeshRegion.BROW_RING; t += listOf(k, n + m, n + k); r += MeshRegion.BROW_RING }
        return AnatomyMesh(verts, level, up, t.toIntArray(), r.toTypedArray())
    }

    companion object {
        /**
         * From [EyeGeometryPx.browPoints] (upper edge + lower edge reversed, 10 points). The edge
         * farther from the eye is taken as the upper one and the end nearer the inner eye corner as
         * the head, whatever order the landmark tables use.
         */
        fun of(eye: EyeGeometryPx): BrowGeometry? {
            val p = eye.browPoints
            if (p.size != 10 || p.any { !it.isFinite }) return null
            var a = p.subList(0, 5); var b = p.subList(5, 10).reversed()
            val f = eye.frame ?: return null
            fun h(l: List<Vec2>) = l.sumOf { -f.toLocal(it).y }
            if (h(b) > h(a)) { val t = a; a = b; b = t }
            if (a[0].distanceTo(eye.innerCorner) < a[4].distanceTo(eye.innerCorner)) { a = a.reversed(); b = b.reversed() }
            return BrowGeometry(eye.side, a, b)
        }
    }
}

/** YCbCr float planes of a patch. */
class Planes(val w: Int, val h: Int, val y: FloatArray, val cb: FloatArray, val cr: FloatArray) {
    fun toPixels(alphaSource: IntArray): IntArray = IntArray(w * h) { k ->
        val r = (y[k] + 1.402f * cr[k]).roundToInt().coerceIn(0, 255)
        val g = (y[k] - 0.344136f * cb[k] - 0.714136f * cr[k]).roundToInt().coerceIn(0, 255)
        val b = (y[k] + 1.772f * cb[k]).roundToInt().coerceIn(0, 255)
        (alphaSource[k] and 0xFF000000.toInt()) or (r shl 16) or (g shl 8) or b
    }

    companion object {
        fun of(p: PixelPatch): Planes {
            val n = p.pixels.size
            val y = FloatArray(n); val cb = FloatArray(n); val cr = FloatArray(n)
            for (k in 0 until n) {
                val v = p.pixels[k]
                val r = (v ushr 16 and 255).toFloat(); val g = (v ushr 8 and 255).toFloat(); val b = (v and 255).toFloat()
                y[k] = 0.299f * r + 0.587f * g + 0.114f * b
                cb[k] = -0.168736f * r - 0.331264f * g + 0.5f * b
                cr[k] = 0.5f * r - 0.418688f * g - 0.081312f * b
            }
            return Planes(p.rect.width, p.rect.height, y, cb, cr)
        }
    }
}

/**
 * Brow segmentation: hair matte (soft alpha, per pixel — keeps the strand structure), the local skin
 * colour (low-frequency estimate from the skin ring around the brow, robust to dark outliers) and
 * how far the hair reaches beyond the landmark contour.
 */
class BrowSegmentation(
    val rect: PixelRect,
    val alpha: FloatArray,
    val skinY: FloatArray, val skinCb: FloatArray, val skinCr: FloatArray,
    /** Signed distance to the brow polygon per pixel. */
    val sd: FloatArray,
    val hairExtent: Double,
    val skinMedian: Double,
    val skinSpread: Double
) {
    companion object {
        fun segment(patch: PixelPatch, brow: BrowGeometry): BrowSegmentation {
            val rect = patch.rect
            val w = rect.width; val h = rect.height; val n = w * h
            val pl = Planes.of(patch)
            val poly = brow.polygon
            val t = max(2.0, brow.thickness)
            val sd = FloatArray(n) { k -> Shapes.signedDistance(poly, rect.left + k % w + 0.5, rect.top + k / w + 0.5).toFloat() }
            // Skin ring well outside the brow; bushy brows reach far beyond the landmark contour, so the skin
            // level is an upper percentile of the ring (hair only makes pixels darker).
            val ringIn = 1.5 * t + 6; val ringOut = 2.6 * t + 12
            val ringVals = ArrayList<Float>()
            for (k in 0 until n) if (sd[k] in ringIn..ringOut) ringVals += pl.y[k]
            ringVals.sort()
            val med = if (ringVals.isNotEmpty()) ringVals[(ringVals.size * 0.7).toInt().coerceAtMost(ringVals.size - 1)].toDouble() else 160.0
            val upperHalf = ringVals.filter { it >= (ringVals.getOrNull(ringVals.size * 2 / 5) ?: 0f) }
            val mad = if (upperHalf.isNotEmpty()) upperHalf.map { kotlin.math.abs(it - med) }.sorted()[upperHalf.size / 2] * 1.4826 else 10.0
            val weights = FloatArray(n) { k -> if (sd[k] in ringIn..ringOut && pl.y[k] > med - 2.0 * mad - 4) 1f else 0f }
            val rad = max(3, (t * 0.9).roundToInt())
            fun lf(v: FloatArray, fallback: Double): FloatArray {
                val f = Blur.weighted(v, weights, w, h, rad)
                return FloatArray(n) { if (f[it].isNaN()) fallback.toFloat() else f[it] }
            }
            val wsum = weights.sum().coerceAtLeast(1f)
            val sY = lf(pl.y, med)
            val sCb = lf(pl.cb, (0 until n).sumOf { (pl.cb[it] * weights[it]).toDouble() } / wsum)
            val sCr = lf(pl.cr, (0 until n).sumOf { (pl.cr[it] * weights[it]).toDouble() } / wsum)
            val s = max(5.0, 2.0 * mad + 0.04 * med)
            val alpha = FloatArray(n) { k ->
                val d = sY[k] - pl.y[k]
                (Shapes.smoothstep(0.6 * s, 2.2 * s, d.toDouble()) * (1.0 - Shapes.smoothstep(HAIR_REACH * t + 4, HAIR_REACH * t + 8, sd[k].toDouble()))).toFloat()
            }
            val hairSd = (0 until n).filter { alpha[it] > 0.4f }.map { sd[it] }.sorted()
            val extent = if (hairSd.size >= 5) hairSd[(hairSd.size * 0.90).toInt().coerceAtMost(hairSd.size - 1)].toDouble() else 0.0
            return BrowSegmentation(rect, alpha, sY, sCb, sCr, sd, extent, med, mad)
        }

        /** How far beyond the landmark contour hair is searched, in brow thicknesses. */
        const val HAIR_REACH = 1.3

        /** Removal margin (px beyond the contour) for a brow of [thickness] whose hair reaches [extent]. */
        fun removalMargin(extent: Double, thickness: Double) = (extent + 2.0).coerceIn(0.2 * thickness + 1, 0.9 * thickness + 6)

        /** Context needed around a brow: the skin ring for the skin estimate. */
        fun contextMargin(thickness: Double) = 2.7 * thickness + 14
    }
}

/**
 * Skin reconstruction under a removed brow: the low frequencies (skin tone, shading) are filled with a
 * multi-resolution membrane (harmonic interpolation from the surrounding skin, no visible patch
 * border), the high frequencies (pores, grain) are copied from an exemplar region of real skin of the
 * same face (forehead above the brow, chosen so it contains no hair), so the area is not blurred.
 */
object SkinInpainter {
    class Result(val lowFrequencyY: FloatArray, val exemplarShift: Vec2?)

    fun inpaint(pl: Planes, mask: FloatArray, up: Vec2, distances: List<Double>, isSkin: (Int) -> Boolean): Result {
        val w = pl.w; val h = pl.h
        // The patch border is always known skin, so the membrane has a boundary on every side.
        for (k in 0 until w * h) { val x = k % w; val y = k / w; if (x < 3 || y < 3 || x >= w - 3 || y >= h - 3) mask[k] = 0f }
        val unknown = BooleanArray(w * h) { mask[it] > 0.02f }
        // Boundary of the membrane = skin only: head hair, lashes or the eye next to the removed brow
        // must not bleed into the rebuilt skin.
        val free = BooleanArray(w * h) { k -> unknown[k] || (!isSkin(k) && k % w in 3 until w - 3 && k / w in 3 until h - 3) }
        if (free.all { it }) for (k in 0 until w * h) free[k] = unknown[k]
        val fy = membrane(pl.y, free, w, h)
        val fcb = membrane(pl.cb, free, w, h)
        val fcr = membrane(pl.cr, free, w, h)
        val blurred = Blur.box(pl.y, w, h, 2)
        val hf = FloatArray(w * h) { pl.y[it] - blurred[it] }
        // Exemplar: per pixel, the first shift (up the forehead, then down) whose source is known, hair-free skin.
        val shifts = (listOf(up) + listOf(up * -1.0)).flatMap { dir -> distances.map { dir * it } }
        var usedShift: Vec2? = null
        var sigma: Double
        run {
            var s2 = 0.0; var m = 0
            for (k in 0 until w * h) if (!unknown[k] && isSkin(k)) { s2 += hf[k] * hf[k]; m++ }
            sigma = if (m > 0) sqrt(s2 / m) else 2.0
        }
        fun source(k: Int): Int {
            for (o in shifts) {
                val sx = (k % w + o.x).roundToInt(); val sy = (k / w + o.y).roundToInt()
                if (sx in 0 until w && sy in 0 until h) { val s = sy * w + sx; if (!unknown[s] && isSkin(s)) { if (usedShift == null) usedShift = o; return s } }
            }
            return -1
        }
        for (k in 0 until w * h) {
            val a = mask[k]
            if (a <= 0f) continue
            val src = source(k)
            val detail = if (src >= 0) (hf[src] * 0.9f).coerceIn(-14f, 14f)
                else (EyeAppearanceRenderer.hashNoise((k % w).toFloat(), (k / w).toFloat()) * sigma).toFloat()
            pl.y[k] += (fy[k] + detail - pl.y[k]) * a
            pl.cb[k] += (fcb[k] - pl.cb[k]) * a
            pl.cr[k] += (fcr[k] - pl.cr[k]) * a
        }
        return Result(fy, usedShift)
    }

    /** Harmonic fill of the [unknown] pixels (Laplace equation, known pixels as boundary), coarse to fine. */
    fun membrane(v: FloatArray, unknown: BooleanArray, w: Int, h: Int): FloatArray {
        val out = v.copyOf()
        if (unknown.none { it }) return out
        if (unknown.all { it }) { out.fill(v.average().toFloat()); return out }
        if (w > 24 && h > 24) {
            val cw = (w + 1) / 2; val ch = (h + 1) / 2
            val cv = FloatArray(cw * ch); val cu = BooleanArray(cw * ch)
            for (j in 0 until ch) for (i in 0 until cw) {
                var s = 0f; var m = 0
                for (dy in 0..1) for (dx in 0..1) {
                    val x = 2 * i + dx; val y = 2 * j + dy
                    if (x < w && y < h && !unknown[y * w + x]) { s += v[y * w + x]; m++ }
                }
                if (m > 0) cv[j * cw + i] = s / m else cu[j * cw + i] = true
            }
            val coarse = membrane(cv, cu, cw, ch)
            for (k in 0 until w * h) if (unknown[k]) {
                val fx = ((k % w) - 0.5) / 2.0; val fy = ((k / w) - 0.5) / 2.0
                val x0 = floor(fx).toInt().coerceIn(0, cw - 1); val y0 = floor(fy).toInt().coerceIn(0, ch - 1)
                val x1 = min(cw - 1, x0 + 1); val y1 = min(ch - 1, y0 + 1)
                val ax = (fx - x0).coerceIn(0.0, 1.0).toFloat(); val ay = (fy - y0).coerceIn(0.0, 1.0).toFloat()
                out[k] = (coarse[y0 * cw + x0] * (1 - ax) + coarse[y0 * cw + x1] * ax) * (1 - ay) + (coarse[y1 * cw + x0] * (1 - ax) + coarse[y1 * cw + x1] * ax) * ay
            }
            relax(out, unknown, w, h, 60)
        } else {
            var s = 0.0; var m = 0
            for (k in 0 until w * h) if (!unknown[k]) { s += v[k]; m++ }
            for (k in 0 until w * h) if (unknown[k]) out[k] = (s / m).toFloat()
            relax(out, unknown, w, h, 300)
        }
        return out
    }

    private fun relax(v: FloatArray, unknown: BooleanArray, w: Int, h: Int, iterations: Int) {
        repeat(iterations) {
            for (y in 0 until h) for (x in 0 until w) {
                val k = y * w + x
                if (!unknown[k]) continue
                var s = 0f; var m = 0
                if (x > 0) { s += v[k - 1]; m++ }
                if (x < w - 1) { s += v[k + 1]; m++ }
                if (y > 0) { s += v[k - w]; m++ }
                if (y < h - 1) { s += v[k + w]; m++ }
                // Over-relaxation speeds up convergence.
                if (m > 0) v[k] += 1.6f * (s / m - v[k])
            }
        }
    }
}

/**
 * The Reference brow, extracted ONCE: hair matte (strand structure and density), the hair colour
 * un-mixed from the skin behind it (C = a*H + (1-a)*S), the skin luminance for relighting, and the
 * mesh used to place it on the Target.
 */
class ReferenceBrowAppearance(
    val geometry: BrowGeometry,
    val margin: Double,
    val rect: PixelRect,
    val alpha: FloatArray,
    val hairY: FloatArray, val hairCb: FloatArray, val hairCr: FloatArray,
    val skinY: FloatArray,
    val meanHair: FloatArray
) {
    val mesh: AnatomyMesh by lazy { geometry.mesh(margin) }

    fun sample(plane: FloatArray, x: Double, y: Double): Float {
        val w = rect.width; val h = rect.height
        val fx = (x - 0.5 - rect.left).coerceIn(0.0, w - 1.0); val fy = (y - 0.5 - rect.top).coerceIn(0.0, h - 1.0)
        val x0 = floor(fx).toInt(); val y0 = floor(fy).toInt()
        val x1 = min(w - 1, x0 + 1); val y1 = min(h - 1, y0 + 1)
        val ax = (fx - x0).toFloat(); val ay = (fy - y0).toFloat()
        return (plane[y0 * w + x0] * (1 - ax) + plane[y0 * w + x1] * ax) * (1 - ay) + (plane[y1 * w + x0] * (1 - ax) + plane[y1 * w + x1] * ax) * ay
    }

    companion object {
        fun requiredRect(brow: BrowGeometry, w: Int, h: Int): PixelRect =
            PixelRect.enclosing(brow.polygon, BrowSegmentation.contextMargin(max(2.0, brow.thickness)), w, h)

        fun build(patch: PixelPatch, brow: BrowGeometry): ReferenceBrowAppearance {
            val seg = BrowSegmentation.segment(patch, brow)
            val pl = Planes.of(patch)
            val n = pl.y.size
            val a = seg.alpha
            val hy = FloatArray(n); val hcb = FloatArray(n); val hcr = FloatArray(n)
            val wgt = FloatArray(n)
            for (k in 0 until n) if (a[k] > 0.25f) {
                hy[k] = ((pl.y[k] - (1 - a[k]) * seg.skinY[k]) / a[k]).coerceIn(0f, 255f)
                hcb[k] = ((pl.cb[k] - (1 - a[k]) * seg.skinCb[k]) / a[k]).coerceIn(-128f, 127f)
                hcr[k] = ((pl.cr[k] - (1 - a[k]) * seg.skinCr[k]) / a[k]).coerceIn(-128f, 127f)
                wgt[k] = a[k] * a[k]
            }
            val ws = wgt.sum()
            val mean = if (ws > 0) floatArrayOf(
                (0 until n).sumOf { (hy[it] * wgt[it]).toDouble() }.toFloat() / ws,
                (0 until n).sumOf { (hcb[it] * wgt[it]).toDouble() }.toFloat() / ws,
                (0 until n).sumOf { (hcr[it] * wgt[it]).toDouble() }.toFloat() / ws
            ) else floatArrayOf(60f, 2f, 6f)
            // Hair colour where the matte is weak: smooth fill from nearby strands.
            val r = max(2, (brow.thickness * 0.5).roundToInt())
            val w = patch.rect.width; val h = patch.rect.height
            val fy = Blur.weighted(hy, wgt, w, h, r); val fcb = Blur.weighted(hcb, wgt, w, h, r); val fcr = Blur.weighted(hcr, wgt, w, h, r)
            for (k in 0 until n) if (a[k] <= 0.25f) {
                hy[k] = if (fy[k].isNaN()) mean[0] else fy[k]
                hcb[k] = if (fcb[k].isNaN()) mean[1] else fcb[k]
                hcr[k] = if (fcr[k].isNaN()) mean[2] else fcr[k]
            }
            val margin = BrowSegmentation.removalMargin(seg.hairExtent, brow.thickness)
            // Only the brow itself: head hair or lashes further away never become part of the new brow.
            for (k in 0 until n) a[k] *= (1.0 - Shapes.smoothstep(margin, margin + 2.0, seg.sd[k].toDouble())).toFloat()
            return ReferenceBrowAppearance(brow, margin, patch.rect, a, hy, hcb, hcr, seg.skinY, mean)
        }
    }
}

/**
 * New brow geometry on the Target: the Reference brow shape (arch, head/body/tail, thickness, length)
 * in face-lateral coordinates normalised by the inter-iris distance, anchored at the Target's inner
 * eye corner (so it follows the Target's interocular distance, perspective and head rotation through
 * [FaceFrame]), placed vertically in the Target's brow region, then the manual brow adjustments.
 */
object BrowShapeAdapter {
    fun place(
        refBrow: BrowGeometry, refEye: EyeGeometryPx, rf: FaceFrame, rIod: Double,
        tgtBrow: BrowGeometry, tgtEye: EyeGeometryPx, tf: FaceFrame, tIod: Double,
        adj: BrowAdjustments
    ): BrowGeometry {
        val side = tgtBrow.side
        val rInner = rf.toLateral(refEye.innerCorner, side)
        val tInner = tf.toLateral(tgtEye.innerCorner, side)
        fun lat(p: Vec2) = tInner + (rf.toLateral(p, side) - rInner) * (tIod / rIod)
        var up = refBrow.upper.map(::lat); var lo = refBrow.lower.map(::lat)
        // Vertical: between the Target's brow region (0) and the Reference brow-to-eye distance (1).
        val tgtHead = tf.toLateral(tgtBrow.lower[4], side)
        val p = adj.referencePlacement.toDouble().coerceIn(0.0, 1.0)
        val dy = (tgtHead.y - lo[4].y) * (1 - p)
        val eyeW = tf.toLateral(tgtEye.outerCorner, side).distanceTo(tInner)
        val lift = adj.liftPercent.coerceIn(BrowAdjustments.LIFT_RANGE) / 100.0 * eyeW
        up = up.map { Vec2(it.x, it.y + dy + lift) }; lo = lo.map { Vec2(it.x, it.y + dy + lift) }
        val head = (up[4] + lo[4]) * 0.5
        val len = 1.0 + adj.lengthPercent.coerceIn(BrowAdjustments.LENGTH_RANGE) / 100.0
        val th = 1.0 + adj.thicknessPercent.coerceIn(BrowAdjustments.THICKNESS_RANGE) / 100.0
        val arch = 1.0 + adj.archPercent.coerceIn(BrowAdjustments.ARCH_RANGE) / 100.0
        val tail = (up[0] + lo[0]) * 0.5
        val centre = up.zip(lo) { a, b -> (a + b) * 0.5 }
        val half = up.zip(lo) { a, b -> (a - b) * 0.5 }
        val newCentre = centre.map { c ->
            val f = if (kotlin.math.abs(tail.x - head.x) > 1e-9) (c.x - head.x) / (tail.x - head.x) else 0.0
            val lineY = head.y + (tail.y - head.y) * f
            val cc = Vec2(c.x, lineY + (c.y - lineY) * arch)
            Vec2(head.x + (cc.x - head.x) * len, head.y + (cc.y - head.y) * len)
        }
        val ang = Math.toRadians(adj.tiltDeg.coerceIn(BrowAdjustments.TILT_RANGE).toDouble())
        fun rot(q: Vec2): Vec2 {
            val d = q - head
            return head + Vec2(d.x * cos(ang) - d.y * sin(ang), d.x * sin(ang) + d.y * cos(ang))
        }
        up = newCentre.zip(half) { c, hv -> rot(c + hv * th) }
        lo = newCentre.zip(half) { c, hv -> rot(c - hv * th) }
        return BrowGeometry(side, up.map { tf.fromLateral(it, side) }, lo.map { tf.fromLateral(it, side) })
    }
}

data class BrowReport(val side: EyeSide, val removedPixels: Int, val hairPixels: Int, val exemplar: Boolean)

/** Removal plan of the Target's own brow, computed from the ORIGINAL pixels before anything is written. */
class BrowPlan(val original: BrowGeometry, val newBrow: BrowGeometry?, val rect: PixelRect, val up: Vec2, val margin: Double, val eyeOpening: List<Vec2> = emptyList(), val eyeWidth: Double = 0.0) {
    var segmentation: BrowSegmentation? = null
}

/**
 * Brow replacement for one side: segment the Target brow, remove it (mask = brow contour + the hair
 * reach measured by the segmentation), rebuild the skin, then draw the Reference hair matte mapped
 * onto the new brow geometry, relit by the Target skin and blended per pixel (alpha = hair density).
 * The old brow is gone before the new one is drawn, so there are never two brows.
 */
class BrowRenderer {
    private var smoothedMargin: Double? = null

    fun reset() { smoothedMargin = null }

    fun plan(original: BrowGeometry, newBrow: BrowGeometry?, up: Vec2, w: Int, h: Int, margin: Double, eyeOpening: List<Vec2> = emptyList(), eyeWidth: Double = 0.0): BrowPlan {
        val t = max(2.0, original.thickness)
        val reach = 2.2 * (t + 2 * margin) + 4
        val pts = ArrayList<Vec2>(original.polygon)
        newBrow?.let { pts += it.polygon }
        val ext = original.polygon.map { it + up * reach }
        val rect = PixelRect.enclosing(pts + ext, BrowSegmentation.contextMargin(t), w, h)
        return BrowPlan(original, newBrow, rect, up, margin, eyeOpening, eyeWidth)
    }

    fun prepare(plan: BrowPlan, originalPatch: PixelPatch, temporal: Double) {
        require(originalPatch.rect == plan.rect)
        val seg = BrowSegmentation.segment(originalPatch, plan.original)
        plan.segmentation = seg
        var m = BrowSegmentation.removalMargin(seg.hairExtent, plan.original.thickness)
        val prev = smoothedMargin
        if (temporal > 0 && prev != null) m = prev + (m - prev) * temporal
        smoothedMargin = m
    }

    val margin: Double? get() = smoothedMargin

    private fun dilate(b: BooleanArray, w: Int, h: Int, r: Int): BooleanArray {
        val tmp = BooleanArray(b.size); val out = BooleanArray(b.size)
        for (y in 0 until h) for (x in 0 until w) { var v = false; for (d in -r..r) { val xx = x + d; if (xx in 0 until w && b[y * w + xx]) { v = true; break } }; tmp[y * w + x] = v }
        for (y in 0 until h) for (x in 0 until w) { var v = false; for (d in -r..r) { val yy = y + d; if (yy in 0 until h && tmp[yy * w + x]) { v = true; break } }; out[y * w + x] = v }
        return out
    }

    fun render(
        plan: BrowPlan,
        patch: PixelPatch,
        ref: ReferenceBrowAppearance?,
        elements: AppearanceElements,
        adj: BrowAdjustments,
        alphaScale: Double,
        occlusion: ((Double, Double) -> Double)?
    ): BrowReport {
        val seg = plan.segmentation ?: error("prepare() first")
        val rect = plan.rect
        val w = rect.width; val h = rect.height; val n = w * h
        val pl = Planes.of(patch)
        val m = smoothedMargin ?: BrowSegmentation.removalMargin(seg.hairExtent, plan.original.thickness)
        fun occ(k: Int) = occlusion?.invoke(rect.left + k % w + 0.5, rect.top + k / w + 0.5) ?: 0.0
        var removed = 0
        var skinLf = seg.skinY
        var exemplar = false
        if (elements.removeTargetBrows && alphaScale > 0) {
            // Removal = brow contour + measured hair reach, plus every detected hair pixel (dilated) so
            // no strand survives at the border; never inside the eye region.
            val hairBin = BooleanArray(n) { seg.alpha[it] > 0.12f }
            val dil = dilate(hairBin, w, h, 2)
            val mask = FloatArray(n) { k ->
                var r = 1.0 - Shapes.smoothstep(m, m + 2.5, seg.sd[k].toDouble())
                // Detected strands just beyond the margin are removed too, but not distant head hair.
                if (dil[k] && seg.sd[k] < m + 0.4 * plan.original.thickness + 3) r = 1.0
                if (plan.eyeOpening.size >= 3 && plan.eyeWidth > 0) {
                    val de = Shapes.signedDistance(plan.eyeOpening, rect.left + k % w + 0.5, rect.top + k / w + 0.5)
                    r *= Shapes.smoothstep(0.10 * plan.eyeWidth, 0.20 * plan.eyeWidth, de)
                }
                (r * alphaScale * (1 - occ(k))).toFloat()
            }
            // Soft edge (1 px) so the rebuilt skin has no hard border.
            val soft = Blur.box(mask, w, h, 1)
            for (k in 0 until n) mask[k] = kotlin.math.max(mask[k] * 0.5f, soft[k]).coerceIn(0f, 1f)
            removed = mask.count { it > 0.5f }
            val t = max(2.0, plan.original.thickness)
            val base = t + 2 * m
            val res = SkinInpainter.inpaint(pl, mask, plan.up, listOf(1.15 * base, 1.5 * base, 1.9 * base, 2.2 * base)) { k ->
                pl.y[k] > seg.skinMedian - 2.5 * seg.skinSpread - 6 && seg.alpha[k] < 0.05f && (seg.sd[k] > m + 2 || mask[k] > 0.02f)
            }
            skinLf = FloatArray(n) { k -> seg.skinY[k] + (res.lowFrequencyY[k] - seg.skinY[k]) * mask[k] }
            exemplar = res.exemplarShift != null
        }
        var hair = 0
        val nb = plan.newBrow
        if (elements.brows && ref != null && nb != null && alphaScale > 0) {
            val tMesh = nb.mesh(ref.margin * nb.thickness / max(1e-6, ref.geometry.thickness))
            val map = MeshMap.build(tMesh, ref.mesh, rect)
            val d = adj.densityPercent.coerceIn(BrowAdjustments.DENSITY_RANGE) / 100.0
            val user = adj.color?.let { c ->
                val r = (c shr 16 and 255).toFloat(); val g = (c shr 8 and 255).toFloat(); val b = (c and 255).toFloat()
                floatArrayOf(0.299f * r + 0.587f * g + 0.114f * b, -0.168736f * r - 0.331264f * g + 0.5f * b, 0.5f * r - 0.418688f * g - 0.081312f * b)
            }
            for (k in 0 until n) {
                if (!map.covered(k)) continue
                val sx = map.sx[k].toDouble(); val sy = map.sy[k].toDouble()
                var a = ref.sample(ref.alpha, sx, sy).toDouble() * (1.0 - Shapes.smoothstep(1.5, 2.0, map.level[k].toDouble()))
                if (a <= 0.003) continue
                a = if (d >= 0) 1 - (1 - a).pow(1 + 2 * d) else a * (1 + d)
                a *= alphaScale * (1 - occ(k))
                if (a <= 0) continue
                val ratio = (skinLf[k] / max(8f, ref.sample(ref.skinY, sx, sy))).toDouble().coerceIn(0.5, 1.8).pow(0.85)
                var hy = ref.sample(ref.hairY, sx, sy) * ratio
                var hcb = ref.sample(ref.hairCb, sx, sy).toDouble()
                var hcr = ref.sample(ref.hairCr, sx, sy).toDouble()
                if (user != null) {
                    hy *= (max(4f, user[0]) / max(4f, ref.meanHair[0])).toDouble().pow(0.8)
                    hcb += (user[1] - ref.meanHair[1]) * 0.9; hcr += (user[2] - ref.meanHair[2]) * 0.9
                }
                pl.y[k] += ((hy - pl.y[k]) * a).toFloat()
                pl.cb[k] += ((hcb - pl.cb[k]) * a).toFloat()
                pl.cr[k] += ((hcr - pl.cr[k]) * a).toFloat()
                if (a > 0.4) hair++
            }
        }
        val out = pl.toPixels(patch.pixels)
        System.arraycopy(out, 0, patch.pixels, 0, n)
        return BrowReport(plan.original.side, removed, hair, exemplar)
    }
}
