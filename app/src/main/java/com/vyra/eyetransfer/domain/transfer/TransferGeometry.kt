package com.vyra.eyetransfer.domain.transfer

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot

/**
 * A point in continuous PIXEL coordinates of one specific bitmap (origin top-left, x right, y down,
 * pixel i covers [i, i+1)). Double precision because it feeds the spline solver.
 * Normalized detector coordinates are converted to this type exactly once, in [EyeGeometryPx.from].
 */
data class Vec2(val x: Double, val y: Double) {
    operator fun plus(o: Vec2) = Vec2(x + o.x, y + o.y)
    operator fun minus(o: Vec2) = Vec2(x - o.x, y - o.y)
    operator fun times(s: Double) = Vec2(x * s, y * s)
    fun dot(o: Vec2) = x * o.x + y * o.y
    fun length() = hypot(x, y)
    fun distanceTo(o: Vec2) = hypot(x - o.x, y - o.y)
    val isFinite: Boolean get() = x.isFinite() && y.isFinite()
}

/** Integer pixel rectangle [left, right) x [top, bottom). */
data class PixelRect(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top
    val isEmpty: Boolean get() = width <= 0 || height <= 0
    val pixelCount: Long get() = if (isEmpty) 0L else width.toLong() * height.toLong()

    /** True if the continuous point lies inside the rectangle. */
    fun contains(x: Double, y: Double): Boolean = x >= left && y >= top && x <= right && y <= bottom

    companion object {
        /** Smallest rectangle containing [points] grown by [margin] px, clamped to a [maxW] x [maxH] image. */
        fun enclosing(points: List<Vec2>, margin: Double, maxW: Int, maxH: Int): PixelRect {
            require(points.isNotEmpty())
            val l = floor(points.minOf { it.x } - margin).toInt().coerceIn(0, maxW)
            val t = floor(points.minOf { it.y } - margin).toInt().coerceIn(0, maxH)
            val r = ceil(points.maxOf { it.x } + margin).toInt().coerceIn(0, maxW)
            val b = ceil(points.maxOf { it.y } + margin).toInt().coerceIn(0, maxH)
            return PixelRect(l, t, r, b)
        }
    }
}

/**
 * Similarity transform (rotation + uniform scale + translation, no reflection):
 * x' = a*x - b*y + tx, y' = b*x + a*y + ty.
 */
data class Similarity2D(val a: Double, val b: Double, val tx: Double, val ty: Double) {
    val scale: Double get() = hypot(a, b)
    val rotationRadians: Double get() = atan2(b, a)

    fun apply(p: Vec2) = Vec2(a * p.x - b * p.y + tx, b * p.x + a * p.y + ty)

    fun inverse(): Similarity2D {
        val d = a * a + b * b
        require(d > 0.0) { "Degenerate similarity" }
        val ia = a / d
        val ib = -b / d
        return Similarity2D(ia, ib, -(ia * tx - ib * ty), -(ib * tx + ia * ty))
    }

    /** The transform that applies this one first and then [next]. */
    fun then(next: Similarity2D) = Similarity2D(
        next.a * a - next.b * b,
        next.a * b + next.b * a,
        next.a * tx - next.b * ty + next.tx,
        next.b * tx + next.a * ty + next.ty
    )

    companion object {
        val IDENTITY = Similarity2D(1.0, 0.0, 0.0, 0.0)

        /** The unique similarity that maps [s1] -> [d1] and [s2] -> [d2]; null if s1 == s2. */
        fun fromTwoPoints(s1: Vec2, s2: Vec2, d1: Vec2, d2: Vec2): Similarity2D? {
            val sx = s2.x - s1.x
            val sy = s2.y - s1.y
            val dx = d2.x - d1.x
            val dy = d2.y - d1.y
            val den = sx * sx + sy * sy
            if (!(den > 1e-12)) return null
            // As complex numbers: (a + ib) = (dx + i dy) / (sx + i sy).
            val a = (dx * sx + dy * sy) / den
            val b = (dy * sx - dx * sy) / den
            val tx = d1.x - (a * s1.x - b * s1.y)
            val ty = d1.y - (b * s1.x + a * s1.y)
            val s = Similarity2D(a, b, tx, ty)
            return if (s.a.isFinite() && s.b.isFinite() && s.tx.isFinite() && s.ty.isFinite()) s else null
        }
    }
}

/** General 2D affine transform: x' = m00*x + m01*y + m02, y' = m10*x + m11*y + m12. */
data class Affine2D(
    val m00: Double, val m01: Double, val m02: Double,
    val m10: Double, val m11: Double, val m12: Double
) {
    val determinant: Double get() = m00 * m11 - m01 * m10

    fun apply(p: Vec2) = Vec2(m00 * p.x + m01 * p.y + m02, m10 * p.x + m11 * p.y + m12)

    companion object {
        fun of(s: Similarity2D) = Affine2D(s.a, -s.b, s.tx, s.b, s.a, s.ty)

        /** Least-squares affine fit src -> dst; null with fewer than 3 points or collinear points. */
        fun fit(src: List<Vec2>, dst: List<Vec2>): Affine2D? {
            require(src.size == dst.size) { "Point lists differ in size" }
            if (src.size < 3) return null
            val ata = Array(3) { DoubleArray(3) }
            val atb = Array(3) { DoubleArray(2) }
            for (i in src.indices) {
                val row = doubleArrayOf(src[i].x, src[i].y, 1.0)
                for (r in 0..2) {
                    for (c in 0..2) ata[r][c] += row[r] * row[c]
                    atb[r][0] += row[r] * dst[i].x
                    atb[r][1] += row[r] * dst[i].y
                }
            }
            val sol = LinearSolver.solve(ata, atb) ?: return null
            val t = Affine2D(sol[0][0], sol[1][0], sol[2][0], sol[0][1], sol[1][1], sol[2][1])
            return if (abs(t.determinant) > 1e-12) t else null
        }
    }
}

/** Dense Gaussian elimination with partial pivoting. Small systems only (spline control points). */
object LinearSolver {
    /** Solves A X = B (A is n x n, B is n x k). Returns null if A is singular. Inputs are not modified. */
    fun solve(a: Array<DoubleArray>, b: Array<DoubleArray>): Array<DoubleArray>? {
        val n = a.size
        require(b.size == n) { "Row count mismatch" }
        val k = b[0].size
        val m = Array(n) { a[it].copyOf() }
        val r = Array(n) { b[it].copyOf() }
        var maxAbs = 0.0
        for (row in m) for (v in row) maxAbs = maxOf(maxAbs, abs(v))
        if (!(maxAbs > 0.0) || !maxAbs.isFinite()) return null
        val eps = 1e-12 * maxAbs
        for (col in 0 until n) {
            var piv = col
            for (row in col + 1 until n) if (abs(m[row][col]) > abs(m[piv][col])) piv = row
            if (abs(m[piv][col]) <= eps) return null
            if (piv != col) {
                val t = m[piv]; m[piv] = m[col]; m[col] = t
                val u = r[piv]; r[piv] = r[col]; r[col] = u
            }
            val p = m[col][col]
            for (row in col + 1 until n) {
                val f = m[row][col] / p
                if (f == 0.0) continue
                for (c in col until n) m[row][c] -= f * m[col][c]
                for (c in 0 until k) r[row][c] -= f * r[col][c]
            }
        }
        val x = Array(n) { DoubleArray(k) }
        for (row in n - 1 downTo 0) {
            for (c in 0 until k) {
                var s = r[row][c]
                for (j in row + 1 until n) s -= m[row][j] * x[j][c]
                x[row][c] = s / m[row][row]
            }
        }
        if (x.any { row -> row.any { !it.isFinite() } }) return null
        return x
    }
}

/**
 * Orthonormal frame of one eye: origin halfway between the corners, u from the outer to the inner
 * corner, v perpendicular and pointing towards the lower lid. The unit is the corner distance, so
 * local coordinates of the same anatomical point are comparable between two photos regardless of
 * head tilt, face size and image resolution.
 */
class EyeFrame(val origin: Vec2, val u: Vec2, val v: Vec2, val width: Double) {
    fun toLocal(p: Vec2): Vec2 {
        val d = p - origin
        return Vec2(d.dot(u) / width, d.dot(v) / width)
    }

    fun toWorld(l: Vec2): Vec2 = origin + u * (l.x * width) + v * (l.y * width)

    /** Angle of the corner line in the image, radians. */
    val tiltRadians: Double get() = atan2(u.y, u.x)

    companion object {
        fun of(outer: Vec2, inner: Vec2, upperMid: Vec2, lowerMid: Vec2): EyeFrame? {
            val w = outer.distanceTo(inner)
            if (!(w > 1e-6) || !w.isFinite()) return null
            val u = (inner - outer) * (1.0 / w)
            var v = Vec2(-u.y, u.x)
            if (v.dot(lowerMid - upperMid) < 0.0) v = v * -1.0
            return EyeFrame((outer + inner) * 0.5, u, v, w)
        }
    }
}
