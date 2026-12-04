package com.vyra.eyetransfer.domain.appearance

import com.vyra.eyetransfer.domain.transfer.PixelRect
import com.vyra.eyetransfer.domain.transfer.Vec2
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/** Anatomical region of a mesh triangle. */
enum class MeshRegion { OPENING, UPPER_LID, LOWER_LID, OUTER, BROW, BROW_RING }

/**
 * Triangle mesh with a FIXED topology: the Reference and the Target mesh of the same part have the
 * same vertices in the same order, so vertex k of one corresponds to vertex k of the other. The
 * transform between them is piecewise affine per triangle (continuous across shared edges), which
 * moves every anatomical part (each lid, each corner, the opening, the ring around it) by its own
 * landmarks instead of one global warp.
 *
 * Per-vertex attributes: [level] (0 on the anatomical contour, 1 on the first ring, 2 on the outer
 * border where blending ends) and [upper] (1 on the upper lid / brow upper edge, 0 on the lower one).
 */
class AnatomyMesh(
    val vertices: List<Vec2>,
    val level: DoubleArray,
    val upper: DoubleArray,
    val triangles: IntArray,
    val regions: Array<MeshRegion>
) {
    init {
        require(level.size == vertices.size && upper.size == vertices.size)
        require(triangles.size == regions.size * 3)
    }

    val triangleCount: Int get() = regions.size

    fun signedArea(t: Int): Double {
        val a = vertices[triangles[3 * t]]; val b = vertices[triangles[3 * t + 1]]; val c = vertices[triangles[3 * t + 2]]
        return ((b.x - a.x) * (c.y - a.y) - (c.x - a.x) * (b.y - a.y)) / 2
    }

    fun bounds(margin: Double, maxW: Int, maxH: Int): PixelRect = PixelRect.enclosing(vertices, margin, maxW, maxH)

    /** Indices of vertices with [level] == 2 (the outer border). */
    val borderVertices: List<Int> get() = level.indices.filter { level[it] >= 1.999 }

    fun withVertices(v: List<Vec2>) = AnatomyMesh(v, level, upper, triangles, regions)

    /** Vertex neighbours (shared triangle edges). */
    val neighbours: List<Set<Int>> by lazy {
        val n = List(vertices.size) { HashSet<Int>() }
        for (t in 0 until triangleCount) {
            val i = triangles[3 * t]; val j = triangles[3 * t + 1]; val k = triangles[3 * t + 2]
            n[i] += j; n[i] += k; n[j] += i; n[j] += k; n[k] += i; n[k] += j
        }
        n
    }

    /** Number of triangles whose orientation differs from the majority (fold-overs). */
    fun foldedTriangles(): Int {
        var pos = 0; var neg = 0
        for (t in 0 until triangleCount) {
            val a = signedArea(t)
            if (abs(a) < 1e-9) continue
            if (a > 0) pos++ else neg++
        }
        return min(pos, neg)
    }
}

/**
 * Backward map of one mesh pair rasterized over [rect] (Target pixels): for each covered pixel the
 * Reference position, the interpolated attributes and the region. Uncovered pixels have NaN in [sx].
 */
class MeshMap(val rect: PixelRect, val sx: FloatArray, val sy: FloatArray, val level: FloatArray, val upper: FloatArray, val region: ByteArray, val bary: Array<FloatArray>?, val tri: IntArray) {
    val width get() = rect.width
    val height get() = rect.height
    fun covered(k: Int) = !sx[k].isNaN()

    companion object {
        const val NONE: Byte = -1

        /**
         * Rasterizes [dst] (Target) over [rect] and maps each pixel to the corresponding position in
         * [src] (Reference) through the barycentric coordinates of the containing triangle.
         */
        fun build(dst: AnatomyMesh, src: AnatomyMesh, rect: PixelRect): MeshMap {
            require(dst.vertices.size == src.vertices.size) { "Meshes must share the topology" }
            val w = rect.width; val h = rect.height; val n = w * h
            val sx = FloatArray(n) { Float.NaN }; val sy = FloatArray(n) { Float.NaN }
            val lv = FloatArray(n); val up = FloatArray(n)
            val reg = ByteArray(n) { NONE }
            val triOf = IntArray(n) { -1 }
            val b0 = FloatArray(n); val b1 = FloatArray(n); val b2 = FloatArray(n)
            for (t in 0 until dst.triangleCount) {
                val ia = dst.triangles[3 * t]; val ib = dst.triangles[3 * t + 1]; val ic = dst.triangles[3 * t + 2]
                val a = dst.vertices[ia]; val b = dst.vertices[ib]; val c = dst.vertices[ic]
                val den = (b.y - c.y) * (a.x - c.x) + (c.x - b.x) * (a.y - c.y)
                if (abs(den) < 1e-9) continue
                val x0 = max(rect.left, floor(min(a.x, min(b.x, c.x))).toInt())
                val x1 = min(rect.right - 1, ceil(max(a.x, max(b.x, c.x))).toInt())
                val y0 = max(rect.top, floor(min(a.y, min(b.y, c.y))).toInt())
                val y1 = min(rect.bottom - 1, ceil(max(a.y, max(b.y, c.y))).toInt())
                val ra = src.vertices[ia]; val rb = src.vertices[ib]; val rc = src.vertices[ic]
                for (py in y0..y1) {
                    val y = py + 0.5
                    for (px in x0..x1) {
                        val k = (py - rect.top) * w + (px - rect.left)
                        if (triOf[k] >= 0) continue
                        val x = px + 0.5
                        val l0 = ((b.y - c.y) * (x - c.x) + (c.x - b.x) * (y - c.y)) / den
                        val l1 = ((c.y - a.y) * (x - c.x) + (a.x - c.x) * (y - c.y)) / den
                        val l2 = 1.0 - l0 - l1
                        val eps = -1e-7
                        if (l0 < eps || l1 < eps || l2 < eps) continue
                        triOf[k] = t
                        sx[k] = (l0 * ra.x + l1 * rb.x + l2 * rc.x).toFloat()
                        sy[k] = (l0 * ra.y + l1 * rb.y + l2 * rc.y).toFloat()
                        lv[k] = (l0 * dst.level[ia] + l1 * dst.level[ib] + l2 * dst.level[ic]).toFloat()
                        up[k] = (l0 * dst.upper[ia] + l1 * dst.upper[ib] + l2 * dst.upper[ic]).toFloat()
                        reg[k] = dst.regions[t].ordinal.toByte()
                        b0[k] = l0.toFloat(); b1[k] = l1.toFloat(); b2[k] = l2.toFloat()
                    }
                }
            }
            return MeshMap(rect, sx, sy, lv, up, reg, arrayOf(b0, b1, b2), triOf)
        }
    }

    /** Barycentric interpolation of a per-vertex value array of the Target mesh at pixel [k]. */
    fun interpolate(mesh: AnatomyMesh, values: DoubleArray, k: Int): Double {
        val t = tri[k]
        if (t < 0 || bary == null) return 0.0
        return bary[0][k] * values[mesh.triangles[3 * t]] + bary[1][k] * values[mesh.triangles[3 * t + 1]] + bary[2][k] * values[mesh.triangles[3 * t + 2]]
    }
}

/** Geometry helpers shared by the anatomy models. */
object Shapes {
    fun smoothstep(e0: Double, e1: Double, x: Double): Double {
        if (e0 == e1) return if (x < e0) 0.0 else 1.0
        val t = ((x - e0) / (e1 - e0)).coerceIn(0.0, 1.0)
        return t * t * (3 - 2 * t)
    }

    fun centroid(p: List<Vec2>) = Vec2(p.sumOf { it.x } / p.size, p.sumOf { it.y } / p.size)

    /** Signed distance to a closed polygon: negative inside. */
    fun signedDistance(poly: List<Vec2>, x: Double, y: Double): Double {
        var inside = false
        var best = Double.MAX_VALUE
        var j = poly.size - 1
        for (i in poly.indices) {
            val a = poly[j]; val b = poly[i]
            if ((b.y > y) != (a.y > y) && x < (a.x - b.x) * (y - b.y) / (a.y - b.y) + b.x) inside = !inside
            val dx = a.x - b.x; val dy = a.y - b.y
            val l2 = dx * dx + dy * dy
            val t = if (l2 > 0) (((x - b.x) * dx + (y - b.y) * dy) / l2).coerceIn(0.0, 1.0) else 0.0
            val qx = b.x + dx * t - x; val qy = b.y + dy * t - y
            best = min(best, qx * qx + qy * qy)
            j = i
        }
        val d = kotlin.math.sqrt(best)
        return if (inside) -d else d
    }

    /** Outward unit normals of a closed polygon, averaged over neighbours to avoid ring fold-overs. */
    fun outwardNormals(poly: List<Vec2>, smoothing: Int = 1): List<Vec2> {
        val n = poly.size
        val c = centroid(poly)
        var normals = List(n) { k ->
            val a = poly[(k - 1 + n) % n]; val b = poly[(k + 1) % n]
            val t = b - a
            var nv = Vec2(t.y, -t.x)
            val len = nv.length()
            nv = if (len > 1e-12) nv * (1.0 / len) else (poly[k] - c).let { it * (1.0 / max(1e-12, it.length())) }
            if (nv.dot(poly[k] - c) < 0) nv * -1.0 else nv
        }
        repeat(smoothing) {
            normals = List(n) { k ->
                val s = normals[(k - 1 + n) % n] + normals[k] * 2.0 + normals[(k + 1) % n]
                s * (1.0 / max(1e-12, s.length()))
            }
        }
        return normals
    }
}
