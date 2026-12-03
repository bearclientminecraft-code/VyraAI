package com.vyra.eyetransfer.domain.transfer

import com.vyra.eyetransfer.domain.analysis.EyeLandmarks
import com.vyra.eyetransfer.domain.analysis.EyeSide
import com.vyra.eyetransfer.domain.analysis.EyebrowLandmarks
import com.vyra.eyetransfer.domain.analysis.FaceFeatures
import com.vyra.eyetransfer.domain.analysis.PointF2

/**
 * One eye in PIXELS of a specific bitmap of the oriented photo (full size, the decoded reference,
 * the decoded output...). Built from normalized detector output, which is resolution independent,
 * so the same [FaceFeatures] can be projected onto any decode size of the same photo.
 */
class EyeGeometryPx(
    val side: EyeSide,
    /** Upper lid, outer corner -> inner corner, corners included (9 points). */
    val upperLid: List<Vec2>,
    /** Lower lid, outer corner -> inner corner, corners included (9 points). */
    val lowerLid: List<Vec2>,
    val irisCenter: Vec2,
    val irisRadius: Double,
    /** All brow landmarks of the same side (may be empty). */
    val browPoints: List<Vec2>
) {
    init {
        require(upperLid.size >= 3 && upperLid.size == lowerLid.size) { "Lid lists must have the same size (>= 3)" }
    }

    val outerCorner: Vec2 get() = upperLid.first()
    val innerCorner: Vec2 get() = upperLid.last()

    /** Closed outline: upper lid outer -> inner, then the lower lid back without repeating the corners. */
    val outline: List<Vec2> get() = upperLid + lowerLid.reversed().drop(1).dropLast(1)

    /** Corner-to-corner distance in pixels. */
    val width: Double get() = outerCorner.distanceTo(innerCorner)

    private val mid: Int get() = upperLid.size / 2

    /** Lid gap in the middle of the eye divided by [width]. */
    val openness: Double get() = if (width > 0.0) upperLid[mid].distanceTo(lowerLid[mid]) / width else 0.0

    val frame: EyeFrame? by lazy { EyeFrame.of(outerCorner, innerCorner, upperLid[mid], lowerLid[mid]) }

    val isFinite: Boolean
        get() = (upperLid + lowerLid + browPoints + irisCenter).all { it.isFinite } && irisRadius.isFinite()

    companion object {
        fun toPx(p: PointF2, width: Int, height: Int) = Vec2(p.x.toDouble() * width, p.y.toDouble() * height)

        fun from(eye: EyeLandmarks, brow: EyebrowLandmarks?, width: Int, height: Int): EyeGeometryPx {
            require(width > 0 && height > 0) { "Bitmap size must be positive" }
            return EyeGeometryPx(
                side = eye.side,
                upperLid = eye.upperLid.map { toPx(it, width, height) },
                lowerLid = eye.lowerLid.map { toPx(it, width, height) },
                irisCenter = toPx(eye.irisCenter, width, height),
                irisRadius = eye.irisRadiusPx(width, height).toDouble(),
                browPoints = brow?.outline?.map { toPx(it, width, height) } ?: emptyList()
            )
        }
    }
}

/** Both eyes of one face projected onto a [width] x [height] bitmap. */
class FaceGeometryPx(val width: Int, val height: Int, val leftEye: EyeGeometryPx, val rightEye: EyeGeometryPx) {
    fun eye(side: EyeSide): EyeGeometryPx = if (side == EyeSide.LEFT) leftEye else rightEye

    /** Distance between the iris centres in pixels. */
    val interocularDistance: Double get() = leftEye.irisCenter.distanceTo(rightEye.irisCenter)

    companion object {
        fun from(features: FaceFeatures, width: Int, height: Int) = FaceGeometryPx(
            width, height,
            EyeGeometryPx.from(features.leftEye, features.leftEyebrow, width, height),
            EyeGeometryPx.from(features.rightEye, features.rightEyebrow, width, height)
        )
    }
}

/** Face-level alignment between two photos, from the two iris centres (head tilt and inter-eye distance). */
object FaceAlignment {
    /** Similarity mapping the target face onto the reference face; null if the eyes coincide. */
    fun targetToReference(target: FaceGeometryPx, reference: FaceGeometryPx): Similarity2D? =
        Similarity2D.fromTwoPoints(
            target.rightEye.irisCenter, target.leftEye.irisCenter,
            reference.rightEye.irisCenter, reference.leftEye.irisCenter
        )

    /** Similarity mapping one eye's corners (outer, inner) of the target onto the same corners of the reference. */
    fun eyeCorners(target: EyeGeometryPx, reference: EyeGeometryPx): Similarity2D? =
        Similarity2D.fromTwoPoints(target.outerCorner, target.innerCorner, reference.outerCorner, reference.innerCorner)
}
