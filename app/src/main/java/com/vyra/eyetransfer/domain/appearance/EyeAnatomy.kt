package com.vyra.eyetransfer.domain.appearance

import com.vyra.eyetransfer.domain.eyeshape.EyeShapeComposer
import com.vyra.eyetransfer.domain.transfer.EyeFrame
import com.vyra.eyetransfer.domain.transfer.EyeGeometryPx
import com.vyra.eyetransfer.domain.transfer.Vec2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.tan

/**
 * Anatomical model of one eye built from its landmarks: the two lids (9 points each, outer → inner,
 * shared corners), the closed opening contour, the iris circle (centre + radius), the pupil (ratio of
 * the iris), a lid band that holds the lashes and the lid fold, and an outer periocular ring that ends
 * below the brow. Every part has its own mesh region, so each one gets its own mask.
 */
class EyeAnatomy private constructor(
    val eye: EyeGeometryPx,
    val frame: EyeFrame,
    /** Closed contour: upper lid outer→inner (9), then lower lid inner→outer without the corners (7). */
    val opening: List<Vec2>,
    val mesh: AnatomyMesh
) {
    val width: Double get() = frame.width
    val irisCenter: Vec2 get() = eye.irisCenter
    val irisRadius: Double get() = eye.irisRadius

    /** Lid band (lashes + fold) contour = mesh ring 1; outer border = ring 2. */
    val lidRing: List<Vec2> get() = mesh.vertices.subList(N, 2 * N)
    val outerRing: List<Vec2> get() = mesh.vertices.subList(2 * N, 3 * N)

    /** Local height above the corner line in eye widths (positive = towards the brow). */
    fun heightOf(p: Vec2) = -frame.toLocal(p).y

    companion object {
        /** Contour points. */
        const val N = 16
        const val RING1_UPPER = 0.20; const val RING1_LOWER = 0.11; const val RING1_CORNER = 0.14
        const val RING2_UPPER = 0.48; const val RING2_LOWER = 0.30; const val RING2_CORNER = 0.30
        /** Skin kept between the outer ring and the lowest brow point, in eye widths. */
        const val BROW_GAP = 0.05

        fun openingContour(eye: EyeGeometryPx): List<Vec2> = eye.upperLid + eye.lowerLid.subList(1, 8).reversed()

        fun lowerIndex(i: Int) = when (i) { 0 -> 0; 8 -> 8; else -> N - i }

        /**
         * [browPoints]: the brow above this eye (any order) — the outer ring is kept below it so the
         * eye region never contains brow hair (no double brows from the eye transfer).
         */
        fun of(eye: EyeGeometryPx, browPoints: List<Vec2> = eye.browPoints): EyeAnatomy? {
            if (eye.upperLid.size != 9 || eye.lowerLid.size != 9 || !eye.isFinite) return null
            val frame = eye.frame ?: return null
            val w = frame.width
            val o = openingContour(eye)
            val normals = Shapes.outwardNormals(o, 2)
            val browLimit = browPoints.takeIf { it.isNotEmpty() }?.minOf { -frame.toLocal(it).y }?.minus(BROW_GAP)
            fun isUpper(k: Int) = k in 1..7
            fun isCorner(k: Int) = k == 0 || k == 8
            fun ring(k: Int, upper: Double, lower: Double, corner: Double, limitScale: Double): Vec2 {
                val d = w * when { isCorner(k) -> corner; isUpper(k) -> upper; else -> lower }
                var q = o[k] + normals[k] * d
                if (browLimit != null && (isUpper(k) || isCorner(k))) {
                    val h0 = -frame.toLocal(o[k]).y
                    val lim = h0 + (browLimit - h0) * limitScale
                    val hq = -frame.toLocal(q).y
                    if (hq > lim && hq > h0) {
                        val f = ((lim - h0) / (hq - h0)).coerceIn(0.12, 1.0)
                        q = o[k] + normals[k] * (d * f)
                    }
                }
                return q
            }
            val r1 = List(N) { ring(it, RING1_UPPER, RING1_LOWER, RING1_CORNER, 0.55) }
            val r2 = List(N) { k ->
                val q = ring(k, RING2_UPPER, RING2_LOWER, RING2_CORNER, 1.0)
                // Ring 2 must stay outside ring 1.
                val d1 = r1[k].distanceTo(o[k]); val d2 = q.distanceTo(o[k])
                if (d2 < d1 + 0.06 * w) o[k] + normals[k] * (d1 + 0.06 * w) else q
            }
            val verts = o + r1 + r2
            val level = DoubleArray(3 * N) { (it / N).toDouble() }
            val upper = DoubleArray(3 * N) { val k = it % N; if (isUpper(k)) 1.0 else if (isCorner(k)) 0.5 else 0.0 }
            val tris = ArrayList<Int>(); val regs = ArrayList<MeshRegion>()
            fun add(a: Int, b: Int, c: Int, r: MeshRegion) {
                if (a == b || b == c || a == c) return
                // Consistent winding: same sign as the canonical layout of the Reference/Target mesh.
                tris += a; tris += b; tris += c; regs += r
            }
            for (i in 0 until 8) add(i, i + 1, lowerIndex(i + 1), MeshRegion.OPENING).also { add(i, lowerIndex(i + 1), lowerIndex(i), MeshRegion.OPENING) }
            for (k in 0 until N) {
                val n = (k + 1) % N
                val lid = if (k < 8) MeshRegion.UPPER_LID else MeshRegion.LOWER_LID
                add(k, n, N + n, lid); add(k, N + n, N + k, lid)
                add(N + k, N + n, 2 * N + n, MeshRegion.OUTER); add(N + k, 2 * N + n, 2 * N + k, MeshRegion.OUTER)
            }
            val mesh = AnatomyMesh(verts, level, upper, tris.toIntArray(), regs.toTypedArray())
            return EyeAnatomy(eye, frame, o, mesh)
        }

        /** Triangles whose orientation differs between two meshes of the same topology (fold-overs). */
        fun foldovers(a: AnatomyMesh, b: AnatomyMesh): Int =
            (0 until a.triangleCount).count { t ->
                val x = a.signedArea(t); val y = b.signedArea(t)
                kotlin.math.abs(x) > 1e-6 && kotlin.math.abs(y) > 1e-6 && (x > 0) != (y > 0)
            }
    }
}

/**
 * Per-eye manual editing on top of the automatic geometry: width (inner corner fixed), height,
 * Canthal Tilt (outer corner and lateral lid parts), lid shapes, iris position/size and freely moved
 * control points. Works in the eye's own frame, so it never touches the other eye or the brows.
 */
object SideEyeEditor {
    fun apply(e: EyeGeometryPx, adj: SideEyeAdjustments, upperOffsets: Map<Int, PointOffset>, lowerOffsets: Map<Int, PointOffset>): EyeGeometryPx {
        if (adj.isNeutral && upperOffsets.isEmpty() && lowerOffsets.isEmpty()) return e
        val f = e.frame ?: return e
        val ws = 1.0 + adj.widthPercent.coerceIn(SideEyeAdjustments.WIDTH_RANGE) / 100.0
        val hs = 1.0 + adj.heightPercent.coerceIn(SideEyeAdjustments.HEIGHT_RANGE) / 100.0
        val t = tan(Math.toRadians(adj.tiltDeg.coerceIn(SideEyeAdjustments.TILT_RANGE).toDouble()))
        // Local: x outer(-0.5) → inner(+0.5), y towards the lower lid. Canonical for lidShape: y up.
        fun canon(p: Vec2) = f.toLocal(p).let { Vec2(it.x, -it.y) }
        val up = EyeShapeComposer.lidShape(e.upperLid.map(::canon).map { Vec2(it.x, it.y * hs) }, adj.upperLid.toDouble(), upperLid = true)
        val lo = EyeShapeComposer.lidShape(e.lowerLid.map(::canon).map { Vec2(it.x, it.y * hs) }, adj.lowerLid.toDouble(), upperLid = false)
        fun place(c: Vec2): Vec2 {
            val x = 0.5 + (c.x - 0.5) * ws
            val y = c.y + (0.5 - x) * t
            return f.toWorld(Vec2(x, -y))
        }
        fun moved(list: List<Vec2>, off: Map<Int, PointOffset>) = list.mapIndexed { i, p ->
            val o = off[i] ?: return@mapIndexed p
            p + Vec2(o.dx * f.width, o.dy * f.width)
        }
        var upper = moved(up.map(::place), upperOffsets)
        var lower = moved(lo.map(::place), lowerOffsets)
        // Corners are shared by both lids.
        val oc = upperOffsets[0] ?: lowerOffsets[0]
        val ic = upperOffsets[8] ?: lowerOffsets[8]
        if (oc != null) { val p = upper[0]; lower = listOf(p) + lower.drop(1); upper = listOf(p) + upper.drop(1) }
        if (ic != null) { val p = upper[8]; lower = lower.dropLast(1) + p; upper = upper.dropLast(1) + p }
        val ci = canon(e.irisCenter)
        val irisLocal = Vec2(0.5 + (ci.x - 0.5) * ws + adj.irisX, ci.y * hs + adj.irisY)
        val iris = place(irisLocal)
        val r = e.irisRadius * (1.0 + adj.irisSizePercent.coerceIn(SideEyeAdjustments.IRIS_SIZE_RANGE) / 100.0)
        return EyeGeometryPx(e.side, upper, lower, iris, max(0.5, r), e.browPoints)
    }

    fun clampIris(e: EyeGeometryPx): EyeGeometryPx {
        val f = e.frame ?: return e
        val l = f.toLocal(e.irisCenter)
        val r = e.irisRadius / f.width
        val x = l.x.coerceIn(-0.5 + 0.6 * r, 0.5 - 0.6 * r)
        return EyeGeometryPx(e.side, e.upperLid, e.lowerLid, f.toWorld(Vec2(x, l.y)), e.irisRadius, e.browPoints).let {
            if (min(x, l.x) == max(x, l.x)) e else it
        }
    }
}
