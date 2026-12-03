package com.vyra.eyetransfer.core.masks

import com.vyra.eyetransfer.domain.masks.Pt
import com.vyra.eyetransfer.domain.masks.PxBox
import com.vyra.eyetransfer.domain.masks.ShapePoint
import kotlin.math.abs

/** Pure 2D geometry for outlines. No Android types, so it runs in JVM unit tests. */
object Geometry {
    const val DEFAULT_SAMPLES_PER_SEGMENT = 8

    fun isFinite(p: Pt) = p.x.isFinite() && p.y.isFinite()

    fun signedArea(poly: List<Pt>): Float {
        var s = 0.0
        for (i in poly.indices) {
            val a = poly[i]
            val b = poly[(i + 1) % poly.size]
            s += a.x.toDouble() * b.y - b.x.toDouble() * a.y
        }
        return (s / 2.0).toFloat()
    }

    fun area(poly: List<Pt>): Float = abs(signedArea(poly))

    fun centroid(poly: List<Pt>): Pt {
        var a = 0.0
        var cx = 0.0
        var cy = 0.0
        for (i in poly.indices) {
            val p = poly[i]
            val q = poly[(i + 1) % poly.size]
            val cross = p.x.toDouble() * q.y - q.x.toDouble() * p.y
            a += cross
            cx += (p.x + q.x) * cross
            cy += (p.y + q.y) * cross
        }
        if (abs(a) < 1e-6) {
            return Pt(poly.map { it.x }.average().toFloat(), poly.map { it.y }.average().toFloat())
        }
        return Pt((cx / (3.0 * a)).toFloat(), (cy / (3.0 * a)).toFloat())
    }

    fun bounds(poly: List<Pt>): PxBox =
        PxBox(poly.minOf { it.x }, poly.minOf { it.y }, poly.maxOf { it.x }, poly.maxOf { it.y })

    /** Evaluates the cubic Hermite segment i -> i+1 (tangents of Catmull-Rom; zero at sharp points). */
    fun segmentPoint(points: List<ShapePoint>, i: Int, t: Float): Pt {
        val n = points.size
        val p0 = points[(i - 1 + n) % n]
        val p1 = points[i % n]
        val p2 = points[(i + 1) % n]
        val p3 = points[(i + 2) % n]
        val m1x = if (p1.sharp) 0f else (p2.p.x - p0.p.x) * 0.5f
        val m1y = if (p1.sharp) 0f else (p2.p.y - p0.p.y) * 0.5f
        val m2x = if (p2.sharp) 0f else (p3.p.x - p1.p.x) * 0.5f
        val m2y = if (p2.sharp) 0f else (p3.p.y - p1.p.y) * 0.5f
        val t2 = t * t
        val t3 = t2 * t
        val h00 = 2f * t3 - 3f * t2 + 1f
        val h10 = t3 - 2f * t2 + t
        val h01 = -2f * t3 + 3f * t2
        val h11 = t3 - t2
        return Pt(
            h00 * p1.p.x + h10 * m1x + h01 * p2.p.x + h11 * m2x,
            h00 * p1.p.y + h10 * m1y + h01 * p2.p.y + h11 * m2y
        )
    }

    /** Polyline of the closed spline through [points]; the result has points.size * perSegment vertices. */
    fun sampleClosed(points: List<ShapePoint>, perSegment: Int = DEFAULT_SAMPLES_PER_SEGMENT): List<Pt> {
        require(perSegment >= 1) { "perSegment must be >= 1" }
        val out = ArrayList<Pt>(points.size * perSegment)
        for (i in points.indices) {
            for (s in 0 until perSegment) out.add(segmentPoint(points, i, s.toFloat() / perSegment))
        }
        return out
    }

    /** True if no two non-adjacent edges of the closed polyline properly cross. */
    fun isSimple(poly: List<Pt>): Boolean {
        val n = poly.size
        if (n < 3) return false
        for (i in 0 until n) {
            val a = poly[i]
            val b = poly[(i + 1) % n]
            for (j in i + 1 until n) {
                if (j == i + 1 || (i == 0 && j == n - 1)) continue
                val c = poly[j]
                val d = poly[(j + 1) % n]
                if (properlyCross(a, b, c, d)) return false
            }
        }
        return true
    }

    private fun orient(a: Pt, b: Pt, c: Pt): Double =
        (b.x.toDouble() - a.x) * (c.y.toDouble() - a.y) - (b.y.toDouble() - a.y) * (c.x.toDouble() - a.x)

    private fun properlyCross(a: Pt, b: Pt, c: Pt, d: Pt): Boolean {
        val o1 = orient(a, b, c)
        val o2 = orient(a, b, d)
        val o3 = orient(c, d, a)
        val o4 = orient(c, d, b)
        return o1 * o2 < 0.0 && o3 * o4 < 0.0
    }
}
