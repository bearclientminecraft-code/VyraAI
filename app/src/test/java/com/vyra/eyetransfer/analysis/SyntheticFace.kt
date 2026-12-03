package com.vyra.eyetransfer.analysis

import com.vyra.eyetransfer.domain.analysis.FaceLandmarkIndices
import com.vyra.eyetransfer.domain.analysis.PointF2
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * TEST INPUT ONLY: builds a landmark list in the shape a detector returns (478 normalized points),
 * with eyes whose geometry is known, so the extraction and overlay maths can be checked exactly.
 * The app itself never uses coordinates like these.
 */
object SyntheticFace {
    class EyeSpec(val cx: Float, val cy: Float, val halfWidthPx: Float, val halfHeightPx: Float, val irisRadiusPx: Float)

    fun build(
        imageW: Int, imageH: Int,
        rightEye: EyeSpec, leftEye: EyeSpec,
        filler: PointF2 = PointF2(0.5f, 0.5f)
    ): List<PointF2> {
        val pts = MutableList(FaceLandmarkIndices.LANDMARK_COUNT) { filler }
        placeEye(pts, FaceLandmarkIndices.RIGHT_EYE, rightEye, imageW, imageH, outerIsLeft = true)
        placeEye(pts, FaceLandmarkIndices.LEFT_EYE, leftEye, imageW, imageH, outerIsLeft = false)
        placeBrow(pts, FaceLandmarkIndices.RIGHT_BROW, rightEye, imageW, imageH, outerIsLeft = true)
        placeBrow(pts, FaceLandmarkIndices.LEFT_BROW, leftEye, imageW, imageH, outerIsLeft = false)
        return pts
    }

    private fun placeEye(
        pts: MutableList<PointF2>, idx: FaceLandmarkIndices.Eye, e: EyeSpec, w: Int, h: Int, outerIsLeft: Boolean
    ) {
        val n = idx.upperLid.size - 1 // 8 steps
        for (i in 0..n) {
            val t = i.toFloat() / n
            val xPx = (e.cx * w) + (if (outerIsLeft) -1 else 1) * e.halfWidthPx * (1f - 2f * t)
            val lift = e.halfHeightPx * sin(PI * t).toFloat()
            pts[idx.upperLid[i]] = PointF2(xPx / w, (e.cy * h - lift) / h)
            pts[idx.lowerLid[i]] = PointF2(xPx / w, (e.cy * h + lift) / h)
        }
        pts[idx.irisCenter] = PointF2(e.cx, e.cy)
        idx.irisRing.forEachIndexed { k, id ->
            val a = k * PI.toFloat() / 2f
            pts[id] = PointF2(e.cx + e.irisRadiusPx * cos(a) / w, e.cy + e.irisRadiusPx * sin(a) / h)
        }
    }

    private fun placeBrow(
        pts: MutableList<PointF2>, idx: FaceLandmarkIndices.Brow, e: EyeSpec, w: Int, h: Int, outerIsLeft: Boolean
    ) {
        val n = idx.upper.size - 1
        for (i in 0..n) {
            val t = i.toFloat() / n
            val xPx = (e.cx * w) + (if (outerIsLeft) -1 else 1) * e.halfWidthPx * (1f - 2f * t)
            pts[idx.upper[i]] = PointF2(xPx / w, (e.cy * h - e.halfWidthPx * 0.9f) / h)
            pts[idx.lower[i]] = PointF2(xPx / w, (e.cy * h - e.halfWidthPx * 0.6f) / h)
        }
    }
}
