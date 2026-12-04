package com.vyra.eyetransfer.video

import com.vyra.eyetransfer.domain.analysis.FaceLandmarkIndices
import com.vyra.eyetransfer.domain.analysis.PointF2
import com.vyra.eyetransfer.domain.videotracking.RawFace
import kotlin.math.cos
import kotlin.math.sin

/**
 * Synthetic 3D head (478 MediaPipe-indexed points) rotated by a known yaw and projected
 * orthographically onto a square image. Only geometry: it checks the math, not real-video quality.
 * Coordinates: X right, Y down, Z away from the camera; face height about 0.8.
 */
object SyntheticHead {
    const val SIZE = 1000
    private const val S = 0.4

    fun face(
        yawDeg: Double = 0.0, openLeft: Double = 1.0, openRight: Double = 1.0,
        gazeX: Double = 0.0, gazeY: Double = 0.0, dx: Double = 0.0, dy: Double = 0.0
    ): RawFace {
        val p = Array(478) { doubleArrayOf(0.0, 0.0, 0.0) }
        // Face oval filler (all other indices): ring of points.
        for (i in p.indices) { val a = i * 0.0131; p[i] = doubleArrayOf(0.36 * sin(a), 0.42 * cos(a), 0.1) }
        p[10] = doubleArrayOf(0.0, -0.40, -0.02); p[152] = doubleArrayOf(0.0, 0.42, -0.02)
        p[234] = doubleArrayOf(-0.38, 0.05, 0.12); p[454] = doubleArrayOf(0.38, 0.05, 0.12)
        p[1] = doubleArrayOf(0.0, 0.08, -0.16)
        eye(p, FaceLandmarkIndices.RIGHT_EYE, -0.16, openRight, gazeX, gazeY, outerSign = -1.0)
        eye(p, FaceLandmarkIndices.LEFT_EYE, 0.16, openLeft, gazeX, gazeY, outerSign = 1.0)
        brow(p, FaceLandmarkIndices.RIGHT_BROW, -0.16, -1.0)
        brow(p, FaceLandmarkIndices.LEFT_BROW, 0.16, 1.0)
        val y = Math.toRadians(yawDeg)
        val pts = ArrayList<PointF2>(478); val z = ArrayList<Float>(478)
        for (q in p) {
            val x2 = q[0] * cos(y) - q[2] * sin(y)
            val z2 = q[0] * sin(y) + q[2] * cos(y)
            pts += PointF2((0.5 + dx + x2 * S).toFloat(), (0.5 + dy + q[1] * S).toFloat())
            z += (z2 * S).toFloat()
        }
        return RawFace(pts, z)
    }

    private fun eye(p: Array<DoubleArray>, idx: FaceLandmarkIndices.Eye, cx: Double, open: Double, gx: Double, gy: Double, outerSign: Double) {
        val half = 0.06; val h = 0.032 * open
        // lids: outer corner -> inner corner, 9 points
        for (k in 0..8) {
            val t = k / 8.0
            val x = cx + outerSign * half * (1 - 2 * t)
            val bump = sin(Math.PI * t)
            p[idx.upperLid[k]] = doubleArrayOf(x, -0.05 - h * bump, -0.03)
            p[idx.lowerLid[k]] = doubleArrayOf(x, -0.05 + 0.7 * h * bump, -0.03)
        }
        val ic = doubleArrayOf(cx + gx * half, -0.05 + gy * 0.02 - 0.003, -0.04)
        p[idx.irisCenter] = ic
        val r = 0.022
        idx.irisRing.forEachIndexed { k, i -> val a = k * Math.PI / 2; p[i] = doubleArrayOf(ic[0] + r * cos(a), ic[1] + r * sin(a), -0.04) }
    }

    private fun brow(p: Array<DoubleArray>, b: FaceLandmarkIndices.Brow, cx: Double, s: Double) {
        b.upper.forEachIndexed { k, i -> p[i] = doubleArrayOf(cx + s * 0.07 * (1 - k / 2.0), -0.16, -0.03) }
        b.lower.forEachIndexed { k, i -> p[i] = doubleArrayOf(cx + s * 0.07 * (1 - k / 2.0), -0.135, -0.03) }
    }

    fun image(): IntArray = IntArray(SIZE * SIZE) { i ->
        val x = i % SIZE; val y = i / SIZE
        (0xFF shl 24) or (((x * 7 + y * 3) and 0xFF) shl 16) or (((x * 2 + y * 5) and 0xFF) shl 8) or ((x xor y) and 0xFF)
    }
}
