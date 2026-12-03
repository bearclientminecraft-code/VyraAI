package com.vyra.eyetransfer.core.masks

import com.vyra.eyetransfer.domain.analysis.AnalysisWarning
import com.vyra.eyetransfer.domain.analysis.EyeLandmarks
import com.vyra.eyetransfer.domain.analysis.EyebrowLandmarks
import com.vyra.eyetransfer.domain.analysis.FaceFeatures
import com.vyra.eyetransfer.domain.analysis.PointF2
import com.vyra.eyetransfer.domain.masks.Pt
import com.vyra.eyetransfer.domain.masks.Circle
import com.vyra.eyetransfer.domain.masks.ClosedShape
import com.vyra.eyetransfer.domain.masks.EyeMask
import com.vyra.eyetransfer.domain.masks.MaskBuildResult
import com.vyra.eyetransfer.domain.masks.MaskFailure
import com.vyra.eyetransfer.domain.masks.MaskSet
import com.vyra.eyetransfer.domain.masks.MaskWarning
import com.vyra.eyetransfer.domain.masks.PupilSource
import com.vyra.eyetransfer.domain.masks.RegionId
import com.vyra.eyetransfer.domain.masks.ShapeMask
import com.vyra.eyetransfer.domain.masks.ShapePoint
import kotlin.math.hypot

/**
 * Builds the first, automatic [MaskSet] from detected [FaceFeatures] (pure logic, no Android types).
 * Every outline point comes from the detector or is derived from those points by the stated
 * proportions; nothing is looked up from a table of face coordinates.
 *
 *  - eye opening: the 16-point eyelid contour, corners kept sharp;
 *  - iris: the detected iris circle; pupil: measured from pixels, else an assumed ratio;
 *  - brows: outline of the 10 brow landmarks, split into upper and lower row geometrically;
 *  - nose bridge: derived from the inner eye corners and the inner brow ends (see [NoseBridgeParams]).
 */
object MaskBuilder {
    /** Pupil radius / iris radius when the pupil cannot be measured. UNCALIBRATED assumption. */
    const val PUPIL_FALLBACK_RATIO = 0.40f
    const val MIN_SHAPE_AREA_PX = 16f

    /**
     * Proportions of the derived nose-bridge outline, as fractions of the distance between the inner
     * eye corners. UNCALIBRATED starting values: the outline is meant to be corrected by hand.
     */
    object NoseBridgeParams {
        const val DROP = 0.45f
        const val BOTTOM_HALF_WIDTH = 0.34f
        const val SIDE_INSET = 0.08f
        const val MIN_INNER_DISTANCE_PX = 8f
    }

    /** Detector output is normalized; masks are in pixels of the oriented photo ([FaceFeatures.imageWidth] x height). */
    fun build(features: FaceFeatures, pupilSampler: LumaSampler? = null): MaskBuildResult {
        val w = features.imageWidth
        val h = features.imageHeight
        if (w <= 0 || h <= 0) return MaskBuildResult.Failure(MaskFailure.DEGENERATE_EYE)
        fun px(p: PointF2) = Pt(p.x * w, p.y * h)
        var clipped = false
        fun clampShape(s: ClosedShape): ClosedShape {
            val pts = s.points.map {
                val x = it.p.x.coerceIn(0f, w.toFloat())
                val y = it.p.y.coerceIn(0f, h.toFloat())
                if (x != it.p.x || y != it.p.y) clipped = true
                ShapePoint(Pt(x, y), it.sharp)
            }
            return ClosedShape(pts)
        }

        val leftEye = eyeMask(RegionId.LEFT_EYE, features.leftEye, w, h, pupilSampler, ::clampShape)
            ?: return MaskBuildResult.Failure(MaskFailure.DEGENERATE_EYE, RegionId.LEFT_EYE)
        val rightEye = eyeMask(RegionId.RIGHT_EYE, features.rightEye, w, h, pupilSampler, ::clampShape)
            ?: return MaskBuildResult.Failure(MaskFailure.DEGENERATE_EYE, RegionId.RIGHT_EYE)

        val leftBrowPts = browPoints(features.leftEyebrow, ::px)
        val rightBrowPts = browPoints(features.rightEyebrow, ::px)
        val leftBrowRing = browRing(leftBrowPts)
            ?: return MaskBuildResult.Failure(MaskFailure.DEGENERATE_BROW, RegionId.LEFT_BROW)
        val rightBrowRing = browRing(rightBrowPts)
            ?: return MaskBuildResult.Failure(MaskFailure.DEGENERATE_BROW, RegionId.RIGHT_BROW)
        val leftBrow = ShapeMask(RegionId.LEFT_BROW, clampShape(ClosedShape(leftBrowRing)))
        val rightBrow = ShapeMask(RegionId.RIGHT_BROW, clampShape(ClosedShape(rightBrowRing)))
        if (!validShape(leftBrow.shape)) return MaskBuildResult.Failure(MaskFailure.DEGENERATE_BROW, RegionId.LEFT_BROW)
        if (!validShape(rightBrow.shape)) return MaskBuildResult.Failure(MaskFailure.DEGENERATE_BROW, RegionId.RIGHT_BROW)

        val bridgePoints = noseBridge(
            rightInnerCorner = px(features.rightEye.innerCorner), leftInnerCorner = px(features.leftEye.innerCorner),
            rightBrow = rightBrowPts, leftBrow = leftBrowPts
        ) ?: return MaskBuildResult.Failure(MaskFailure.DEGENERATE_NOSE_BRIDGE, RegionId.NOSE_BRIDGE)
        val bridge = ShapeMask(RegionId.NOSE_BRIDGE, clampShape(ClosedShape(bridgePoints)))
        if (!validShape(bridge.shape)) return MaskBuildResult.Failure(MaskFailure.DEGENERATE_NOSE_BRIDGE, RegionId.NOSE_BRIDGE)

        val warnings = linkedSetOf<MaskWarning>()
        if (AnalysisWarning.LEFT_EYE_CLOSED in features.warnings || AnalysisWarning.RIGHT_EYE_CLOSED in features.warnings) {
            warnings += MaskWarning.EYE_PARTLY_CLOSED
        }
        if (leftEye.pupilSource != PupilSource.MEASURED || rightEye.pupilSource != PupilSource.MEASURED) {
            warnings += MaskWarning.PUPIL_NOT_MEASURED
        }
        if (clipped) warnings += MaskWarning.REGION_CLIPPED_TO_IMAGE

        return MaskBuildResult.Success(MaskSet(w, h, leftEye, rightEye, leftBrow, rightBrow, bridge, warnings))
    }

    /** Both brow edges together; the ring is derived geometrically, so the upper/lower labels do not matter. */
    private fun browPoints(b: EyebrowLandmarks, px: (PointF2) -> Pt): List<Pt> = (b.upper + b.lower).map(px)

    fun validShape(shape: ClosedShape): Boolean {
        if (shape.points.any { !Geometry.isFinite(it.p) }) return false
        val poly = Geometry.sampleClosed(shape.points)
        return Geometry.area(poly) >= MIN_SHAPE_AREA_PX && Geometry.isSimple(poly)
    }

    private fun eyeMask(
        id: RegionId,
        eye: EyeLandmarks,
        w: Int,
        h: Int,
        sampler: LumaSampler?,
        clamp: (ClosedShape) -> ClosedShape
    ): EyeMask? {
        fun px(p: PointF2) = Pt(p.x * w, p.y * h)
        val outer = px(eye.outerCorner)
        val inner = px(eye.innerCorner)
        val shape = clamp(ClosedShape(eye.outline.map { val q = px(it); ShapePoint(q, sharp = q == outer || q == inner) }))
        if (!validShape(shape)) return null
        val radius = eye.irisRadiusPx(w, h)
        val center = px(eye.irisCenter)
        if (!(radius > 0f) || !radius.isFinite() || !Geometry.isFinite(center)) return null
        val iris = Circle(center, radius)
        val measured = sampler?.let { PupilEstimator.estimate(iris, it) }
        val pupil = measured ?: Circle(iris.center, iris.radius * PUPIL_FALLBACK_RATIO)
        return EyeMask(
            id = id, opening = shape, iris = iris, pupil = pupil,
            pupilSource = if (measured != null) PupilSource.MEASURED else PupilSource.ASSUMED_RATIO
        )
    }

    /**
     * Ring through the brow landmarks. The points are split into two rows by the line between the two
     * most distant points (so the code does not depend on which index belongs to the upper row); each
     * row is ordered along that line and the rows are joined into one ring. The two extreme points
     * along the line are sharp (brow ends). Null if the points cannot form two rows.
     */
    internal fun browRing(points: List<Pt>): List<ShapePoint>? {
        if (points.size < 6 || points.any { !Geometry.isFinite(it) }) return null
        var bi = 0
        var bj = 1
        var best = -1f
        for (i in points.indices) for (j in i + 1 until points.size) {
            val d = hypot(points[i].x - points[j].x, points[i].y - points[j].y)
            if (d > best) { best = d; bi = i; bj = j }
        }
        if (best < 2f) return null
        val a = points[bi]
        val ux = (points[bj].x - a.x) / best
        val uy = (points[bj].y - a.y) / best

        class Item(val p: Pt, val t: Float, val side: Float)
        val items = points.map { Item(it, (it.x - a.x) * ux + (it.y - a.y) * uy, ux * (it.y - a.y) - uy * (it.x - a.x)) }
        val rowA = items.filter { it.side >= 0f }.sortedBy { it.t }
        val rowB = items.filter { it.side < 0f }.sortedByDescending { it.t }
        if (rowA.size < 2 || rowB.size < 2) return null

        val tMin = items.minOf { it.t }
        val tMax = items.maxOf { it.t }
        return (rowA + rowB).map { ShapePoint(it.p, sharp = it.t == tMin || it.t == tMax) }
    }

    /**
     * Six-point outline between the eyes: right inner brow end -> left inner brow end -> left side
     * (inner eye corner moved towards the midline) -> bottom left -> bottom right -> right side.
     * "Down" is chosen so that it points from the brows towards the eyes, so it works for any
     * photo rotation or mirroring.
     */
    internal fun noseBridge(rightInnerCorner: Pt, leftInnerCorner: Pt, rightBrow: List<Pt>, leftBrow: List<Pt>): List<ShapePoint>? {
        val rc = rightInnerCorner
        val lc = leftInnerCorner
        val ex = lc.x - rc.x
        val ey = lc.y - rc.y
        val d = hypot(ex, ey)
        if (!(d >= NoseBridgeParams.MIN_INNER_DISTANCE_PX)) return null
        val ux = ex / d
        val uy = ey / d

        val rBrow = rightBrow
        val lBrow = leftBrow
        if (rBrow.isEmpty() || lBrow.isEmpty()) return null
        val lCentroid = Pt(lBrow.map { it.x }.average().toFloat(), lBrow.map { it.y }.average().toFloat())
        val rCentroid = Pt(rBrow.map { it.x }.average().toFloat(), rBrow.map { it.y }.average().toFloat())
        val rInner = rBrow.minBy { hypot(it.x - lCentroid.x, it.y - lCentroid.y) }
        val lInner = lBrow.minBy { hypot(it.x - rCentroid.x, it.y - rCentroid.y) }

        val mid = Pt((rc.x + lc.x) / 2f, (rc.y + lc.y) / 2f)
        val browMid = Pt((rInner.x + lInner.x) / 2f, (rInner.y + lInner.y) / 2f)
        var nx = -uy
        var ny = ux
        if (nx * (mid.x - browMid.x) + ny * (mid.y - browMid.y) < 0f) { nx = -nx; ny = -ny }

        val inset = NoseBridgeParams.SIDE_INSET * d
        val drop = NoseBridgeParams.DROP * d
        val half = NoseBridgeParams.BOTTOM_HALF_WIDTH * d
        fun at(base: Pt, along: Float, down: Float) = Pt(base.x + ux * along + nx * down, base.y + uy * along + ny * down)

        return listOf(
            ShapePoint(rInner),
            ShapePoint(lInner),
            ShapePoint(at(lc, -inset, 0f)),
            ShapePoint(at(mid, half, drop)),
            ShapePoint(at(mid, -half, drop)),
            ShapePoint(at(rc, inset, 0f))
        )
    }
}
