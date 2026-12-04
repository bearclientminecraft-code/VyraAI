package com.vyra.eyetransfer.domain.eyeshape

import com.vyra.eyetransfer.domain.analysis.EyeSide
import com.vyra.eyetransfer.domain.analysis.HeadPose
import com.vyra.eyetransfer.domain.eyeanalysis.FaceFrame
import com.vyra.eyetransfer.domain.transfer.EyeGeometryPx
import com.vyra.eyetransfer.domain.transfer.FaceGeometryPx
import com.vyra.eyetransfer.domain.transfer.Vec2
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

enum class GazeMode { CENTER, PRESERVE_TARGET, PRESERVE_REFERENCE }

/** SHAPE: the Target's own eyes are reshaped (identity kept). SHAPE_AND_APPEARANCE: the Reference eye texture is used too. */
enum class TransferMode { SHAPE, SHAPE_AND_APPEARANCE }

/** Manual corrections on top of the automatic values. Every value 0 = neutral = automatic result. */
data class EyeAdjustments(
    /** 0..1: how much of the Reference shape (lids, tilt, width/height proportions) is used. */
    val shapeStrength: Float = 1f,
    /** Added to the automatic canthal tilt, degrees. */
    val tiltOffsetDeg: Float = 0f,
    val widthPercent: Float = 0f,
    val heightPercent: Float = 0f,
    /** + moves both eyes apart, in percent of half the inter-eye distance. */
    val spacingPercent: Float = 0f,
    /** -1 rounder arch .. +1 flatter/straighter lid. */
    val upperLidShape: Float = 0f,
    val lowerLidShape: Float = 0f,
    /** Iris offset in eye widths: x + = towards the outer corner, y + = up. */
    val irisOffsetX: Float = 0f,
    val irisOffsetY: Float = 0f,
    val irisSizePercent: Float = 0f,
    /** 0..1: how much both eyes are made identical (0 keeps the natural asymmetry). */
    val symmetry: Float = 0f
) {
    companion object {
        val TILT_RANGE = -12f..12f
        val WIDTH_RANGE = -15f..15f
        val HEIGHT_RANGE = -30f..30f
        val SPACING_RANGE = -8f..8f
        val LID_RANGE = -1f..1f
        val IRIS_OFFSET_RANGE = -0.15f..0.15f
        val IRIS_SIZE_RANGE = -15f..15f
    }
}

/** Final geometry of one eye plus the numbers shown to the user. */
class ComposedEye(
    val geometry: EyeGeometryPx,
    val referenceTiltDeg: Double,
    val targetTiltDeg: Double,
    /** Tilt before the manual offset. */
    val automaticTiltDeg: Double,
    val finalTiltDeg: Double
)

class ComposedFace(val left: ComposedEye, val right: ComposedEye) {
    fun eye(side: EyeSide) = if (side == EyeSide.LEFT) left else right
    fun geometry(width: Int, height: Int) = FaceGeometryPx(width, height, left.geometry, right.geometry)
}

/**
 * Builds the final eye geometry on the Target face from the Reference shape:
 * lid profiles, eye-opening proportions and canthal tilt come from the Reference (by [EyeAdjustments.shapeStrength]),
 * size and position are adapted to the Target face (inner corners stay anchored, width follows the
 * Reference's eye-width / inter-eye ratio within +-15 %, the upper lid never comes closer than
 * 0.2 eye widths to the brow), and the iris is placed by the gaze mode independently of the shape.
 */
object EyeShapeComposer {
    const val MIN_TILT = -20.0
    const val MAX_TILT = 25.0
    const val MAX_WIDTH_ADAPT = 0.15
    const val BROW_CLEARANCE = 0.20

    fun compose(
        target: FaceGeometryPx,
        targetPose: HeadPose?,
        reference: FaceGeometryPx,
        referencePose: HeadPose?,
        adj: EyeAdjustments,
        gaze: GazeMode,
        /** See [FaceFrame.of]; the Target frame only (the Reference photo is always near-frontal). */
        targetMinCos: Double = FaceFrame.MIN_COS
    ): ComposedFace? {
        val tf = FaceFrame.of(target, targetPose, targetMinCos) ?: return null
        val rf = FaceFrame.of(reference, referencePose) ?: return null
        val sides = listOf(EyeSide.LEFT, EyeSide.RIGHT)
        val t = sides.associateWith { EyeShape.of(target.eye(it), tf) ?: return null }
        val r = sides.associateWith { EyeShape.of(reference.eye(it), rf) ?: return null }
        val tIod = tf.toFace(target.leftEye.irisCenter).distanceTo(tf.toFace(target.rightEye.irisCenter))
        val rIod = rf.toFace(reference.leftEye.irisCenter).distanceTo(rf.toFace(reference.rightEye.irisCenter))
        if (!(tIod > 0.0) || !(rIod > 0.0)) return null
        val k = adj.shapeStrength.toDouble().coerceIn(0.0, 1.0)

        class Draft(var tilt: Double, var autoTilt: Double, var width: Double, var upper: List<Vec2>, var lower: List<Vec2>)
        val drafts = sides.associateWith { side ->
            val ts = t.getValue(side); val rs = r.getValue(side)
            val upper = blend(ts.upper, rs.upper, k)
            val lower = blend(ts.lower, rs.lower, k)
            val hScale = 1.0 + adj.heightPercent / 100.0
            val up2 = lidShape(upper.map { Vec2(it.x, it.y * hScale) }, adj.upperLidShape.toDouble(), upperLid = true)
            val lo2 = lidShape(lower.map { Vec2(it.x, it.y * hScale) }, adj.lowerLidShape.toDouble(), upperLid = false)
            val autoTilt = ts.tiltDeg + k * (rs.tiltDeg - ts.tiltDeg)
            val ratio = (rs.width / rIod) / (ts.width / tIod)
            val adapt = 1.0 + k * (ratio - 1.0).coerceIn(-MAX_WIDTH_ADAPT, MAX_WIDTH_ADAPT)
            val width = ts.width * adapt * (1.0 + adj.widthPercent / 100.0)
            Draft(autoTilt + adj.tiltOffsetDeg, autoTilt, width, up2, lo2)
        }
        // Symmetry: pull both eyes towards their mean (canonical x is lateral, so the mean is mirror-correct).
        val s = adj.symmetry.toDouble().coerceIn(0.0, 1.0)
        if (s > 0.0) {
            val a = drafts.getValue(EyeSide.LEFT); val b = drafts.getValue(EyeSide.RIGHT)
            val mTilt = (a.tilt + b.tilt) / 2; val mW = (a.width + b.width) / 2
            val mUp = a.upper.zip(b.upper) { p, q -> (p + q) * 0.5 }
            val mLo = a.lower.zip(b.lower) { p, q -> (p + q) * 0.5 }
            for (d in listOf(a, b)) {
                d.tilt += (mTilt - d.tilt) * s
                d.width += (mW - d.width) * s
                d.upper = d.upper.zip(mUp) { p, q -> p + (q - p) * s }
                d.lower = d.lower.zip(mLo) { p, q -> p + (q - p) * s }
            }
        }

        val scale = sqrt(tf.yawCos * tf.pitchCos)
        val result = sides.associateWith { side ->
            val d = drafts.getValue(side)
            val ts = t.getValue(side); val rs = r.getValue(side)
            val tEye = target.eye(side)
            val tilt = d.tilt.coerceIn(MIN_TILT, MAX_TILT)
            val inner = ts.innerCorner + Vec2(adj.spacingPercent / 100.0 * tIod / 2, 0.0)
            // Keep skin between the upper lid and the brow.
            val brows = tEye.browPoints.map { tf.toLateral(it, side) }
            val upper = if (brows.isNotEmpty()) capBelowBrow(d.upper, inner, d.width, tilt, brows.minOf { it.y } - BROW_CLEARANCE * ts.width) else d.upper
            val irisRadiusPx = tEye.irisRadius * (1.0 + adj.irisSizePercent / 100.0)
            val irisCanon = IrisPlacement.place(
                upper = upper, lower = d.lower,
                radius = irisRadiusPx / scale / d.width,
                mode = gaze,
                targetIris = Vec2(ts.iris.x, ts.irisLidFraction),
                referenceIris = Vec2(rs.iris.x, rs.irisLidFraction),
                offset = Vec2(adj.irisOffsetX.toDouble(), adj.irisOffsetY.toDouble())
            )
            fun img(c: Vec2) = EyeShape.place(c, inner, d.width, tilt, tf, side)
            val geom = EyeGeometryPx(
                side = side,
                upperLid = upper.map(::img),
                lowerLid = d.lower.map(::img),
                irisCenter = img(irisCanon),
                irisRadius = irisRadiusPx,
                browPoints = tEye.browPoints
            )
            ComposedEye(geom, rs.tiltDeg, ts.tiltDeg, d.autoTilt, tilt)
        }
        return ComposedFace(result.getValue(EyeSide.LEFT), result.getValue(EyeSide.RIGHT))
    }

    private fun blend(a: List<Vec2>, b: List<Vec2>, k: Double) = a.zip(b) { p, q -> p + (q - p) * k }

    /**
     * Lid shape control: the lid's height profile h(x)/hmax is raised to the power 2^(-amount).
     * amount > 0 flattens the lid (closer to straight, fuller near the corners), < 0 makes a rounder arch.
     * Corners (h = 0) and the highest point stay where they are.
     */
    fun lidShape(lid: List<Vec2>, amount: Double, upperLid: Boolean): List<Vec2> {
        if (amount == 0.0) return lid
        val sign = if (upperLid) 1.0 else -1.0
        val hmax = lid.maxOf { it.y * sign }
        if (!(hmax > 1e-9)) return lid
        val e = 2.0.pow(-amount.coerceIn(-1.0, 1.0))
        return lid.map { p ->
            val h = p.y * sign
            if (h <= 0.0) p else Vec2(p.x, sign * hmax * (h / hmax).pow(e))
        }
    }

    /** Lowers upper-lid points whose lateral face y would exceed [maxY] (canonical in, canonical out). */
    private fun capBelowBrow(upper: List<Vec2>, inner: Vec2, width: Double, tiltDeg: Double, maxY: Double): List<Vec2> {
        val t = kotlin.math.tan(Math.toRadians(tiltDeg))
        val midY = inner.y + width * t / 2
        return upper.map { c ->
            val y = midY + (c.y + c.x * t) * width
            if (y <= maxY) c else Vec2(c.x, (maxY - midY) / width - c.x * t)
        }
    }
}

/**
 * Where the iris goes inside the new eye opening (canonical coordinates). The shape transfer never
 * moves the iris: its position is decided here.
 * - CENTER: straight gaze. Horizontally almost central (2 % nasal, as in a relaxed straight gaze);
 *   vertically by anatomy, not by the geometric centre: the iris rests on the lower lid and the upper
 *   lid covers 10-45 % of its radius.
 * - PRESERVE_TARGET / PRESERVE_REFERENCE: the same horizontal position and the same height between
 *   the lids as in that photo.
 * Always: visible sclera stays on both sides (centre at most 0.5 - 0.85 r from the middle) and the
 * centre stays between the lids.
 */
object IrisPlacement {
    const val NASAL_BIAS = -0.02

    fun place(
        upper: List<Vec2>,
        lower: List<Vec2>,
        radius: Double,
        mode: GazeMode,
        /** x = canonical x, y = height fraction between the lids, measured on the Target. */
        targetIris: Vec2,
        referenceIris: Vec2,
        offset: Vec2
    ): Vec2 {
        val r = max(0.0, radius)
        val maxX = max(0.0, 0.5 - 0.85 * r)
        val x = (when (mode) {
            GazeMode.CENTER -> NASAL_BIAS
            GazeMode.PRESERVE_TARGET -> targetIris.x
            GazeMode.PRESERVE_REFERENCE -> referenceIris.x
        } + offset.x).coerceIn(-maxX, maxX)
        val up = EyeShape.lidY(upper, x)
        val lo = EyeShape.lidY(lower, x)
        var y = when (mode) {
            GazeMode.CENTER -> {
                val restOnLowerLid = lo + 0.95 * r
                val minY = up - 0.9 * r   // upper lid covers at most 0.45 r ... at least 0.1 r
                val maxY = up - 0.55 * r
                if (minY <= maxY) restOnLowerLid.coerceIn(minY, maxY) else (up + lo) / 2
            }
            GazeMode.PRESERVE_TARGET -> lo + targetIris.y.coerceIn(0.0, 1.0) * (up - lo)
            GazeMode.PRESERVE_REFERENCE -> lo + referenceIris.y.coerceIn(0.0, 1.0) * (up - lo)
        }
        y += offset.y
        if (up > lo) y = y.coerceIn(lo, up)
        return Vec2(x, y)
    }

    /** Distance of [p] from the closest point of the opening edge along x, as a sanity helper for tests. */
    fun scleraShow(x: Double, r: Double): Pair<Double, Double> = Pair(abs(-0.5 - (x - r)), abs(0.5 - (x + r))).let { (a, b) -> Pair(min(a, 1.0), min(b, 1.0)) }
}
