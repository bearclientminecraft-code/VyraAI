package com.vyra.eyetransfer.domain.eyeshape

import com.vyra.eyetransfer.domain.transfer.BlendMask
import com.vyra.eyetransfer.domain.transfer.EyeBlendMask
import com.vyra.eyetransfer.domain.transfer.EyeGeometryPx
import com.vyra.eyetransfer.domain.transfer.EyeTransferPlanner
import com.vyra.eyetransfer.domain.transfer.EyeWarpPlan
import com.vyra.eyetransfer.domain.transfer.PixelRect
import com.vyra.eyetransfer.domain.transfer.PlanResult
import com.vyra.eyetransfer.domain.transfer.Similarity2D
import com.vyra.eyetransfer.domain.transfer.ThinPlateSpline
import com.vyra.eyetransfer.domain.transfer.TransferFailure
import com.vyra.eyetransfer.domain.transfer.Vec2
import com.vyra.eyetransfer.domain.transfer.WarpField
import com.vyra.eyetransfer.domain.transfer.WarpModel
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * Mask of a SHAPE warp: the whole region of interest, fading out over [feather] px towards its border.
 * Because the warp is pinned to the identity on that border, the faded zone contains (almost) unchanged
 * pixels of the same photo: there is no seam, no colour mismatch and no "pasted" look.
 */
class RegionFeatherMask(val roi: PixelRect, val feather: Double, val opening: List<Vec2>) : BlendMask {
    private val xs = DoubleArray(opening.size) { opening[it].x }
    private val ys = DoubleArray(opening.size) { opening[it].y }

    override fun signedDistance(x: Double, y: Double): Double {
        var best = Double.POSITIVE_INFINITY
        var inside = false
        var j = xs.size - 1
        for (i in xs.indices) {
            val ax = xs[j]; val ay = ys[j]; val bx = xs[i]; val by = ys[i]
            if ((by > y) != (ay > y) && x < (ax - bx) * (y - by) / (ay - by) + bx) inside = !inside
            val ex = ax - bx; val ey = ay - by
            val len2 = ex * ex + ey * ey
            val t = if (len2 > 0.0) (((x - bx) * ex + (y - by) * ey) / len2).coerceIn(0.0, 1.0) else 0.0
            val dx = x - (bx + t * ex); val dy = y - (by + t * ey)
            best = min(best, dx * dx + dy * dy)
            j = i
        }
        val d = kotlin.math.sqrt(best)
        return if (inside) -d else d
    }

    override fun alpha(x: Double, y: Double, sd: Double): Double {
        val edge = min(min(x - roi.left, roi.right - x), min(y - roi.top, roi.bottom - y))
        val v = (edge / feather).coerceIn(0.0, 1.0)
        return v * v * (3.0 - 2.0 * v)
    }
}

/**
 * Warp plans that give a Target eye a new geometry ([final]).
 *
 * [planShape]: the Target's OWN eye is moved into the new shape (backward warp final -> original,
 * same photo). Control points: 16 lid landmarks + iris centre + iris edges; the region border and the
 * brow are pinned (identity), so nothing outside the eye region moves. This keeps the identity, skin
 * texture, lashes and lighting of the Target untouched.
 *
 * [planAppearance]: the Reference eye texture is warped into the new shape (final -> Reference),
 * with the feathered eye mask covering both the new and the original opening.
 */
object EyeReshapePlanner {
    const val GRID_STEP = 4
    const val MARGIN_SIDE = 0.55
    const val MARGIN_UP = 0.60
    const val MARGIN_DOWN = 0.50
    const val FEATHER = 0.12
    const val MIN_RELATIVE_JACOBIAN = 0.15
    private val REGULARIZATION = doubleArrayOf(0.0, 0.002, 0.02, 0.2)

    /**
     * [splitX]: image x that separates the two eyes (half-way between the inner corners). The region of
     * this eye never crosses it, so the two eye regions never overlap. [eyeIsLeftOfSplit] tells on
     * which side of it this eye lies.
     */
    fun planShape(
        final: EyeGeometryPx,
        original: EyeGeometryPx,
        imageWidth: Int,
        imageHeight: Int,
        splitX: Double,
        eyeIsLeftOfSplit: Boolean
    ): PlanResult {
        if (!final.isFinite || !original.isFinite) return PlanResult.Failure(TransferFailure.INCONSISTENT_LANDMARKS)
        val w = original.width
        if (!(w > 4.0)) return PlanResult.Failure(TransferFailure.TARGET_FACE_TOO_SMALL)
        val pts = final.outline + original.outline + final.irisCenter + original.irisCenter
        var l = floor(pts.minOf { it.x } - MARGIN_SIDE * w)
        var r = ceil(pts.maxOf { it.x } + MARGIN_SIDE * w)
        val t = floor(pts.minOf { it.y } - MARGIN_UP * w)
        val b = ceil(pts.maxOf { it.y } + MARGIN_DOWN * w)
        if (eyeIsLeftOfSplit) r = min(r, floor(splitX)) else l = max(l, ceil(splitX))
        val roi = PixelRect(
            l.toInt().coerceIn(0, imageWidth), t.toInt().coerceIn(0, imageHeight),
            r.toInt().coerceIn(0, imageWidth), b.toInt().coerceIn(0, imageHeight)
        )
        if (roi.isEmpty || roi.width < 8 || roi.height < 8) return PlanResult.Failure(TransferFailure.INCONSISTENT_LANDMARKS)
        // The eye itself must lie inside the region with room for the feather.
        val feather = max(3.0, FEATHER * w)
        for (p in final.outline + original.outline) {
            if (p.x < roi.left + feather || p.x > roi.right - feather || p.y < roi.top + feather || p.y > roi.bottom - feather) {
                return PlanResult.Failure(TransferFailure.REFERENCE_EYE_CUT_OFF.takeIf { false } ?: TransferFailure.INCONSISTENT_LANDMARKS)
            }
        }

        val src = ArrayList<Vec2>(); val dst = ArrayList<Vec2>()
        src += EyeTransferPlanner.controlPoints(final); dst += EyeTransferPlanner.controlPoints(original)
        val eyePts = ArrayList(src)
        val minGap = 0.10 * w
        fun pin(p: Vec2) {
            if (eyePts.all { it.distanceTo(p) > minGap } && src.all { it.distanceTo(p) > 1.0 }) { src += p; dst += p }
        }
        // Pin the border of the region (identity) every ~1/10 eye width.
        val step = max(6.0, w / 10.0)
        var x = roi.left.toDouble()
        while (x <= roi.right) { pin(Vec2(x, roi.top.toDouble())); pin(Vec2(x, roi.bottom.toDouble())); x += step }
        var y = roi.top.toDouble()
        while (y <= roi.bottom) { pin(Vec2(roi.left.toDouble(), y)); pin(Vec2(roi.right.toDouble(), y)); y += step }
        // Pin the brow: reshaping the eye must not move the eyebrow.
        for (p in original.browPoints) if (roi.contains(p.x, p.y)) pin(p)

        var field: WarpField? = null
        var model = WarpModel.THIN_PLATE_SPLINE
        for ((i, lambda) in REGULARIZATION.withIndex()) {
            val tps = ThinPlateSpline.fit(src, dst, lambda) ?: continue
            val f = WarpField.build(roi, GRID_STEP) { px, py -> tps.map(px, py) }
            if (f.minRelativeJacobian(1.0) >= MIN_RELATIVE_JACOBIAN) {
                field = f
                model = if (i == 0) WarpModel.THIN_PLATE_SPLINE else WarpModel.SMOOTHED_SPLINE
                break
            }
        }
        if (field == null) return PlanResult.Failure(TransferFailure.WARP_FAILED)
        val readRoi = PixelRect.enclosing(field.allNodes(), 2.0, imageWidth, imageHeight)
        val mask = RegionFeatherMask(roi, feather, EyeBlendMask.smoothOpening(final))
        return PlanResult.Success(EyeWarpPlan(final.side, final, original, mask, roi, readRoi, field, model, Similarity2D.IDENTITY))
    }

    /** Reference texture in the new shape (see [EyeTransferPlanner.plan]). */
    fun planAppearance(
        final: EyeGeometryPx,
        originalTarget: EyeGeometryPx,
        reference: EyeGeometryPx,
        targetWidth: Int,
        targetHeight: Int,
        referenceWidth: Int,
        referenceHeight: Int
    ): PlanResult = EyeTransferPlanner.plan(final, reference, targetWidth, targetHeight, referenceWidth, referenceHeight, originalTarget)
}
