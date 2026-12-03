package com.vyra.eyetransfer.domain.transfer

import com.vyra.eyetransfer.core.masks.Geometry
import com.vyra.eyetransfer.domain.analysis.EyeSide
import com.vyra.eyetransfer.domain.masks.Pt
import com.vyra.eyetransfer.domain.masks.ShapePoint
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Blend mask of one Target eye. The core is the eyelid opening (smooth spline through the 16 lid
 * landmarks, reusing the mask module's [Geometry]) grown by an eyelid band; the band reaches further
 * above the eye (upper lid / crease) than below and never reaches the brow. The edge is a smoothstep
 * ramp of [feather] px.
 */
class EyeBlendMask(
    val opening: List<Vec2>,
    val frame: EyeFrame,
    val upperReach: Double,
    val lowerReach: Double,
    val feather: Double
) {
    private val n = opening.size
    private val xs = DoubleArray(n) { opening[it].x }
    private val ys = DoubleArray(n) { opening[it].y }

    /** Signed distance to the opening outline in px: negative inside, positive outside. */
    fun signedDistance(x: Double, y: Double): Double {
        var best = Double.POSITIVE_INFINITY
        var inside = false
        var j = n - 1
        for (i in 0 until n) {
            val ax = xs[j]; val ay = ys[j]; val bx = xs[i]; val by = ys[i]
            if ((by > y) != (ay > y) && x < (ax - bx) * (y - by) / (ay - by) + bx) inside = !inside
            val ex = ax - bx; val ey = ay - by
            val len2 = ex * ex + ey * ey
            val t = if (len2 > 0.0) (((x - bx) * ex + (y - by) * ey) / len2).coerceIn(0.0, 1.0) else 0.0
            val dx = x - (bx + t * ex); val dy = y - (by + t * ey)
            val d2 = dx * dx + dy * dy
            if (d2 < best) best = d2
            j = i
        }
        val d = sqrt(best)
        return if (inside) -d else d
    }

    /** How far the band reaches at (x, y): more above the eye than below, blended smoothly. */
    fun reachAt(x: Double, y: Double): Double {
        val t = frame.toLocal(Vec2(x, y)).y // < 0 above the eye
        val k = (0.5 - 0.5 * (t / 0.25).coerceIn(-1.0, 1.0)) // 1 above, 0 below
        return lowerReach + (upperReach - lowerReach) * k
    }

    /** Mask value 0..1 for a pixel centre whose signed distance is [sd]. */
    fun alpha(x: Double, y: Double, sd: Double = signedDistance(x, y)): Double {
        val reach = reachAt(x, y)
        val v = ((reach + feather * 0.5 - sd) / feather).coerceIn(0.0, 1.0)
        return v * v * (3.0 - 2.0 * v)
    }

    /** Largest distance from the opening at which alpha can be > 0. */
    val maxExtent: Double get() = max(upperReach, lowerReach) + feather * 0.5

    companion object {
        const val UPPER_REACH = 0.40
        const val LOWER_REACH = 0.22
        const val FEATHER = 0.14
        /** The band stops at this fraction of the gap between the upper lid and the brow. */
        const val BROW_GAP_FRACTION = 0.70
        const val MIN_UPPER_REACH = 0.08

        fun forEye(eye: EyeGeometryPx): EyeBlendMask? {
            val frame = eye.frame ?: return null
            val w = eye.width
            val outer = eye.outerCorner
            val inner = eye.innerCorner
            val shape = eye.outline.map {
                ShapePoint(Pt(it.x.toFloat(), it.y.toFloat()), sharp = it == outer || it == inner)
            }
            val poly = Geometry.sampleClosed(shape).map { Vec2(it.x.toDouble(), it.y.toDouble()) }
            var upper = UPPER_REACH * w
            if (eye.browPoints.isNotEmpty()) {
                val lidTop = eye.upperLid.minOf { frame.toLocal(it).y }
                val browBottom = eye.browPoints.maxOf { frame.toLocal(it).y }
                val gap = (lidTop - browBottom) * w
                if (gap > 0.0) upper = min(upper, BROW_GAP_FRACTION * gap)
            }
            upper = max(upper, MIN_UPPER_REACH * w)
            return EyeBlendMask(poly, frame, upper, LOWER_REACH * w, max(2.0, FEATHER * w))
        }
    }
}

/** Everything needed to render one eye: mask, regions of interest and the target -> reference warp. */
class EyeWarpPlan(
    val side: EyeSide,
    val target: EyeGeometryPx,
    val reference: EyeGeometryPx,
    val mask: EyeBlendMask,
    /** Region of the Target bitmap that may change. */
    val targetRoi: PixelRect,
    /** Region of the Reference bitmap the warp reads from. */
    val referenceRoi: PixelRect,
    val field: WarpField,
    val model: WarpModel,
    val cornerSimilarity: Similarity2D
)

sealed interface PlanResult {
    data class Success(val plan: EyeWarpPlan) : PlanResult
    data class Failure(val reason: TransferFailure) : PlanResult
}

/**
 * Geometric alignment of one Reference eye onto one Target eye.
 *
 * 1. A similarity from the Target eye corners to the Reference eye corners handles head tilt, eye
 *    size and position (the "global" part).
 * 2. A thin-plate spline through corresponding landmarks (16 lid points, iris centre, two iris
 *    edge points on the corner axis) handles the rest: different eye width/height, lid shape, gaze.
 *    Twelve anchor points on an ellipse around the eye follow the plain similarity, so the warp fades
 *    into a rigid motion away from the eye and the mask edge sits in calm territory.
 * 3. The warp is checked for folds; if the exact spline folds, a smoothed spline and finally an
 *    affine fit are used.
 * The mapping goes Target pixel -> Reference pixel (backward warping, no holes).
 */
object EyeTransferPlanner {
    const val GRID_STEP = 4
    const val ANCHOR_COUNT = 12
    const val ANCHOR_RX = 1.35
    const val ANCHOR_RY = 1.05
    /** Minimum Jacobian relative to the corner similarity: below this the warp is treated as folded. */
    const val MIN_RELATIVE_JACOBIAN = 0.12
    private val REGULARIZATION = doubleArrayOf(0.0, 0.002, 0.02, 0.2)

    /** Corresponding landmarks of one eye, in the same order for every photo. */
    fun controlPoints(eye: EyeGeometryPx): List<Vec2> {
        val frame = eye.frame ?: return eye.outline + eye.irisCenter
        val r = eye.irisRadius
        return eye.outline + eye.irisCenter + (eye.irisCenter + frame.u * r) + (eye.irisCenter - frame.u * r)
    }

    /** Anchor ring around the eye in the eye's own frame (units of eye width). */
    fun anchors(frame: EyeFrame): List<Vec2> = (0 until ANCHOR_COUNT).map { k ->
        val a = 2.0 * PI * k / ANCHOR_COUNT
        frame.toWorld(Vec2(ANCHOR_RX * cos(a), ANCHOR_RY * sin(a)))
    }

    fun plan(
        target: EyeGeometryPx,
        reference: EyeGeometryPx,
        targetWidth: Int,
        targetHeight: Int,
        referenceWidth: Int,
        referenceHeight: Int
    ): PlanResult {
        require(target.side == reference.side) { "Eyes of different sides" }
        if (!target.isFinite || !reference.isFinite) return PlanResult.Failure(TransferFailure.INCONSISTENT_LANDMARKS)
        val tFrame = target.frame ?: return PlanResult.Failure(TransferFailure.TARGET_FACE_TOO_SMALL)
        reference.frame ?: return PlanResult.Failure(TransferFailure.REFERENCE_FACE_TOO_SMALL)
        val sim = FaceAlignment.eyeCorners(target, reference)
            ?: return PlanResult.Failure(TransferFailure.INCONSISTENT_LANDMARKS)
        val mask = EyeBlendMask.forEye(target) ?: return PlanResult.Failure(TransferFailure.TARGET_FACE_TOO_SMALL)

        val roi = PixelRect.enclosing(mask.opening, mask.maxExtent + 2.0, targetWidth, targetHeight)
        if (roi.isEmpty) return PlanResult.Failure(TransferFailure.TARGET_FACE_TOO_SMALL)

        val tAnchors = anchors(tFrame)
        val src = controlPoints(target) + tAnchors
        val dst = controlPoints(reference) + tAnchors.map { sim.apply(it) }
        val expectedArea = sim.scale * sim.scale

        var field: WarpField? = null
        var model = WarpModel.THIN_PLATE_SPLINE
        for ((i, lambda) in REGULARIZATION.withIndex()) {
            val tps = ThinPlateSpline.fit(src, dst, lambda) ?: continue
            val f = WarpField.build(roi, GRID_STEP) { x, y -> tps.map(x, y) }
            if (f.minRelativeJacobian(expectedArea) >= MIN_RELATIVE_JACOBIAN) {
                field = f
                model = if (i == 0) WarpModel.THIN_PLATE_SPLINE else WarpModel.SMOOTHED_SPLINE
                break
            }
        }
        if (field == null) {
            val affine = Affine2D.fit(src, dst)
            if (affine != null && affine.determinant / expectedArea >= MIN_RELATIVE_JACOBIAN) {
                field = WarpField.build(roi, GRID_STEP) { x, y -> affine.apply(Vec2(x, y)) }
                model = WarpModel.AFFINE
            }
        }
        if (field == null) return PlanResult.Failure(TransferFailure.WARP_FAILED)

        // The eye opening itself must be fully available in the Reference photo.
        val tol = 0.5
        for (p in mask.opening) {
            val q = field.map(p.x, p.y)
            if (q.x < -tol || q.y < -tol || q.x > referenceWidth + tol || q.y > referenceHeight + tol) {
                return PlanResult.Failure(TransferFailure.REFERENCE_EYE_CUT_OFF)
            }
        }
        val refRoi = PixelRect.enclosing(field.borderImage(), 3.0, referenceWidth, referenceHeight)
        if (refRoi.isEmpty) return PlanResult.Failure(TransferFailure.REFERENCE_EYE_CUT_OFF)

        return PlanResult.Success(EyeWarpPlan(target.side, target, reference, mask, roi, refRoi, field, model, sim.inverse()))
    }

    /** Degrees between two angles, folded into -180..180. */
    internal fun angleDifferenceDegrees(a: Double, b: Double): Double {
        var d = Math.toDegrees(a - b) % 360.0
        if (d > 180.0) d -= 360.0
        if (d < -180.0) d += 360.0
        return d
    }

    internal fun isClose(a: Double, b: Double, tol: Double) = abs(a - b) <= tol
}
