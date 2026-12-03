package com.vyra.eyetransfer.domain.transfer

import kotlin.math.ln
import kotlin.math.sqrt

/**
 * 2D thin-plate spline f: R^2 -> R^2 that maps every source control point onto its destination
 * (exactly with regularization 0, approximately otherwise) and bends as little as possible in between.
 *
 * Inputs are normalized (mean removed, RMS radius 1) before solving, so the system is equally well
 * conditioned for a 40 px eye and a 900 px eye. Outputs stay in destination pixels.
 */
class ThinPlateSpline private constructor(
    private val cx: DoubleArray,
    private val cy: DoubleArray,
    private val wx: DoubleArray,
    private val wy: DoubleArray,
    private val ax: DoubleArray,
    private val ay: DoubleArray,
    private val meanX: Double,
    private val meanY: Double,
    private val scale: Double
) {
    fun map(x: Double, y: Double): Vec2 {
        val nx = (x - meanX) / scale
        val ny = (y - meanY) / scale
        var fx = ax[0] + ax[1] * nx + ax[2] * ny
        var fy = ay[0] + ay[1] * nx + ay[2] * ny
        for (i in cx.indices) {
            val dx = nx - cx[i]
            val dy = ny - cy[i]
            val r2 = dx * dx + dy * dy
            if (r2 > 1e-20) {
                val u = r2 * ln(r2)
                fx += wx[i] * u
                fy += wy[i] * u
            }
        }
        return Vec2(fx, fy)
    }

    fun map(p: Vec2): Vec2 = map(p.x, p.y)

    companion object {
        /** Radial basis U(r) = r^2 log r^2, written with r^2 directly. */
        internal fun kernel(r2: Double): Double = if (r2 > 1e-20) r2 * ln(r2) else 0.0

        /**
         * Fits the spline. [regularization] >= 0 trades exact interpolation for smoothness (in the
         * normalized units). Returns null for fewer than 3 points, all-collinear points, non-finite
         * input or a singular system (e.g. duplicate source points with regularization 0).
         */
        fun fit(src: List<Vec2>, dst: List<Vec2>, regularization: Double = 0.0): ThinPlateSpline? {
            require(src.size == dst.size) { "Point lists differ in size" }
            require(regularization >= 0.0) { "Regularization must be >= 0" }
            val n = src.size
            if (n < 3) return null
            if (src.any { !it.isFinite } || dst.any { !it.isFinite }) return null
            val meanX = src.sumOf { it.x } / n
            val meanY = src.sumOf { it.y } / n
            val scale = sqrt(src.sumOf { (it.x - meanX) * (it.x - meanX) + (it.y - meanY) * (it.y - meanY) } / n)
            if (!(scale > 1e-9)) return null
            val px = DoubleArray(n) { (src[it].x - meanX) / scale }
            val py = DoubleArray(n) { (src[it].y - meanY) / scale }

            val m = n + 3
            val a = Array(m) { DoubleArray(m) }
            val b = Array(m) { DoubleArray(2) }
            for (i in 0 until n) {
                for (j in 0 until n) {
                    val dx = px[i] - px[j]
                    val dy = py[i] - py[j]
                    a[i][j] = kernel(dx * dx + dy * dy)
                }
                a[i][i] += regularization
                a[i][n] = 1.0; a[i][n + 1] = px[i]; a[i][n + 2] = py[i]
                a[n][i] = 1.0; a[n + 1][i] = px[i]; a[n + 2][i] = py[i]
                b[i][0] = dst[i].x
                b[i][1] = dst[i].y
            }
            val sol = LinearSolver.solve(a, b) ?: return null
            return ThinPlateSpline(
                cx = px, cy = py,
                wx = DoubleArray(n) { sol[it][0] }, wy = DoubleArray(n) { sol[it][1] },
                ax = doubleArrayOf(sol[n][0], sol[n + 1][0], sol[n + 2][0]),
                ay = doubleArrayOf(sol[n][1], sol[n + 1][1], sol[n + 2][1]),
                meanX = meanX, meanY = meanY, scale = scale
            )
        }
    }
}

/**
 * A mapping (target pixel -> reference pixel) evaluated on a regular grid over [rect] and bilinearly
 * interpolated in between. Evaluating the spline at every pixel would cost (#control points) logs per
 * pixel; the grid keeps the warp smooth and makes a fold check (Jacobian sign per cell) cheap.
 */
class WarpField private constructor(
    val rect: PixelRect,
    val step: Int,
    private val cols: Int,
    private val rows: Int,
    private val xs: DoubleArray,
    private val ys: DoubleArray
) {
    /** Maps a continuous target position (inside or slightly outside [rect]) to the reference. */
    fun map(x: Double, y: Double): Vec2 {
        val gx = ((x - rect.left) / step).coerceIn(0.0, (cols - 1).toDouble())
        val gy = ((y - rect.top) / step).coerceIn(0.0, (rows - 1).toDouble())
        val i = minOf(gx.toInt(), cols - 2).coerceAtLeast(0)
        val j = minOf(gy.toInt(), rows - 2).coerceAtLeast(0)
        val fx = gx - i
        val fy = gy - j
        val i00 = j * cols + i
        val i10 = i00 + 1
        val i01 = i00 + cols
        val i11 = i01 + 1
        val mx = (xs[i00] * (1 - fx) + xs[i10] * fx) * (1 - fy) + (xs[i01] * (1 - fx) + xs[i11] * fx) * fy
        val my = (ys[i00] * (1 - fx) + ys[i10] * fx) * (1 - fy) + (ys[i01] * (1 - fx) + ys[i11] * fx) * fy
        return Vec2(mx, my)
    }

    /**
     * Smallest Jacobian determinant over all grid cells, divided by [expectedArea] (the area scale of
     * the plain corner similarity). Values <= 0 mean the warp folds over itself; small positive values
     * mean extreme compression.
     */
    fun minRelativeJacobian(expectedArea: Double): Double {
        var worst = Double.POSITIVE_INFINITY
        val s2 = step.toDouble() * step
        for (j in 0 until rows - 1) for (i in 0 until cols - 1) {
            val k = j * cols + i
            val dxdi = xs[k + 1] - xs[k]
            val dydi = ys[k + 1] - ys[k]
            val dxdj = xs[k + cols] - xs[k]
            val dydj = ys[k + cols] - ys[k]
            val det = (dxdi * dydj - dxdj * dydi) / s2
            if (!det.isFinite()) return Double.NEGATIVE_INFINITY
            worst = minOf(worst, det / expectedArea)
        }
        return worst
    }

    /** Image of the border of [rect] under the mapping (sampled at every grid node on the border). */
    fun borderImage(): List<Vec2> {
        val out = ArrayList<Vec2>(2 * (cols + rows))
        for (i in 0 until cols) { out += node(i, 0); out += node(i, rows - 1) }
        for (j in 0 until rows) { out += node(0, j); out += node(cols - 1, j) }
        return out
    }

    /** Every grid node's image (bounds of everything the warp can read). */
    fun allNodes(): List<Vec2> = xs.indices.map { Vec2(xs[it], ys[it]) }

    private fun node(i: Int, j: Int) = Vec2(xs[j * cols + i], ys[j * cols + i])

    companion object {
        fun build(rect: PixelRect, step: Int, f: (Double, Double) -> Vec2): WarpField {
            require(!rect.isEmpty) { "Empty rectangle" }
            require(step >= 1) { "Step must be >= 1" }
            val cols = rect.width / step + 2
            val rows = rect.height / step + 2
            val xs = DoubleArray(cols * rows)
            val ys = DoubleArray(cols * rows)
            for (j in 0 until rows) for (i in 0 until cols) {
                val p = f((rect.left + i * step).toDouble(), (rect.top + j * step).toDouble())
                xs[j * cols + i] = p.x
                ys[j * cols + i] = p.y
            }
            return WarpField(rect, step, cols, rows, xs, ys)
        }
    }
}
