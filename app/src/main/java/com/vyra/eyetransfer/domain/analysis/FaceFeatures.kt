package com.vyra.eyetransfer.domain.analysis

import kotlin.math.hypot

/**
 * A point in **normalized coordinates of the orientation-corrected photo**:
 * x = pixelX / width, y = pixelY / height, both 0..1 (slightly outside when a landmark lies beyond
 * the frame). Resolution independent: the same value is valid for the full photo, the analysis
 * bitmap and the preview.
 */
data class PointF2(val x: Float, val y: Float)

data class BoundsF2(val left: Float, val top: Float, val right: Float, val bottom: Float)

/**
 * Which eye, as labelled by the landmark model: LEFT is the eye on the right half of an
 * unmirrored photo (the subject's own left eye), RIGHT the one on the left half.
 */
enum class EyeSide { LEFT, RIGHT }

class EyeLandmarks(
    val side: EyeSide,
    /** Closed eyelid outline (upper lid outer→inner, then lower lid inner→outer). */
    val outline: List<PointF2>,
    /** Upper lid, outer corner → inner corner (both corners included). */
    val upperLid: List<PointF2>,
    /** Lower lid, outer corner → inner corner (both corners included). */
    val lowerLid: List<PointF2>,
    val outerCorner: PointF2,
    val innerCorner: PointF2,
    val irisCenter: PointF2,
    /** Four points on the iris boundary. */
    val irisRing: List<PointF2>
) {
    /**
     * The model reports the iris only. The pupil is concentric with it, so its centre is the iris
     * centre; the pupil size is not measured.
     */
    val pupilCenter: PointF2 get() = irisCenter

    /** Mean iris radius in pixels of a [width] x [height] photo (x and y are scaled separately). */
    fun irisRadiusPx(width: Int, height: Int): Float =
        irisRing.map { dist(it, irisCenter, width, height) }.average().toFloat()

    /** Lid gap divided by eye width (about 0.25–0.35 for an open eye, near 0 when closed). */
    fun openness(width: Int, height: Int): Float {
        val gap = dist(upperLid[MID], lowerLid[MID], width, height)
        val eyeWidth = dist(outerCorner, innerCorner, width, height)
        return if (eyeWidth > 0f) gap / eyeWidth else 0f
    }

    companion object {
        /** Index of the lid landmark in the middle of the eye (same position in both lid lists). */
        const val MID = 4
    }
}

class EyebrowLandmarks(
    val side: EyeSide,
    /** Upper edge, outer end → inner end. */
    val upper: List<PointF2>,
    /** Lower edge, outer end → inner end. */
    val lower: List<PointF2>,
    val outline: List<PointF2>
)

/**
 * Head orientation estimated from the 3D face mesh (MediaPipe x, y and relative depth z).
 * yaw > 0: the subject's left cheek is farther from the camera (head turned towards the subject's
 * right); pitch > 0: the chin is closer than the forehead (head tilted up); roll: angle of the
 * cheek-to-cheek line against the photo's horizontal, clockwise positive (image y points down).
 */
data class HeadPose(val yawDeg: Double, val pitchDeg: Double, val rollDeg: Double)

enum class AnalysisWarning { MULTIPLE_FACES, SMALL_FACE, LEFT_EYE_CLOSED, RIGHT_EYE_CLOSED }

/** Result of a successful detection. Coordinates are normalized, see [PointF2]. */
class FaceFeatures(
    /** Size of the orientation-corrected photo the coordinates refer to. */
    val imageWidth: Int,
    val imageHeight: Int,
    val faceCount: Int,
    val faceBounds: BoundsF2,
    val leftEye: EyeLandmarks,
    val rightEye: EyeLandmarks,
    val leftEyebrow: EyebrowLandmarks,
    val rightEyebrow: EyebrowLandmarks,
    val warnings: List<AnalysisWarning>,
    /** Null when the detector did not provide depth (older callers, synthetic test input). */
    val headPose: HeadPose? = null
)

internal fun dist(a: PointF2, b: PointF2, width: Int, height: Int): Float =
    hypot((a.x - b.x) * width, (a.y - b.y) * height)
