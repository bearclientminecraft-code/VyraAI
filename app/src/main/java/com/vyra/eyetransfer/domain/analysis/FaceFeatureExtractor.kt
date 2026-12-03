package com.vyra.eyetransfer.domain.analysis

/**
 * Turns raw landmark lists (one list of 478 normalized points per detected face) into
 * [FaceFeatures]. Pure Kotlin: no Android, no model. It only re-arranges what the detector found;
 * it never invents positions.
 */
object FaceFeatureExtractor {
    /** Landmarks may lie slightly outside 0..1 because of rounding; more than this means "cut off". */
    const val EDGE_TOLERANCE = 0.005f
    const val MIN_OPENNESS = 0.12f
    const val MIN_IRIS_DISTANCE_PX = 80f

    fun extract(faces: List<List<PointF2>>, imageWidth: Int, imageHeight: Int): AnalysisResult {
        if (imageWidth <= 0 || imageHeight <= 0) return AnalysisResult.Failure(AnalysisFailure.IMAGE_UNREADABLE)
        if (faces.isEmpty()) return AnalysisResult.Failure(AnalysisFailure.NO_FACE)
        // Without the refined mesh there are no iris points; refuse instead of guessing.
        val usable = faces.filter { it.size >= FaceLandmarkIndices.LANDMARK_COUNT }
        if (usable.isEmpty() || usable.any { f -> f.any { !it.x.isFinite() || !it.y.isFinite() } }) {
            return AnalysisResult.Failure(AnalysisFailure.DETECTION_FAILED)
        }

        val face = usable.maxByOrNull { area(bounds(it), imageWidth, imageHeight) }!!
        val faceBounds = bounds(face)

        val leftEye = eye(EyeSide.LEFT, FaceLandmarkIndices.LEFT_EYE, face)
        val rightEye = eye(EyeSide.RIGHT, FaceLandmarkIndices.RIGHT_EYE, face)
        val eyePoints = listOf(leftEye, rightEye).flatMap { it.outline + it.irisRing + it.irisCenter }
        if (eyePoints.any { outside(it) }) return AnalysisResult.Failure(AnalysisFailure.EYES_OUT_OF_FRAME)

        val warnings = buildList {
            if (usable.size > 1) add(AnalysisWarning.MULTIPLE_FACES)
            if (dist(leftEye.irisCenter, rightEye.irisCenter, imageWidth, imageHeight) < MIN_IRIS_DISTANCE_PX) {
                add(AnalysisWarning.SMALL_FACE)
            }
            if (leftEye.openness(imageWidth, imageHeight) < MIN_OPENNESS) add(AnalysisWarning.LEFT_EYE_CLOSED)
            if (rightEye.openness(imageWidth, imageHeight) < MIN_OPENNESS) add(AnalysisWarning.RIGHT_EYE_CLOSED)
        }

        return AnalysisResult.Success(
            FaceFeatures(
                imageWidth = imageWidth,
                imageHeight = imageHeight,
                faceCount = usable.size,
                faceBounds = faceBounds,
                leftEye = leftEye,
                rightEye = rightEye,
                leftEyebrow = brow(EyeSide.LEFT, FaceLandmarkIndices.LEFT_BROW, face),
                rightEyebrow = brow(EyeSide.RIGHT, FaceLandmarkIndices.RIGHT_BROW, face),
                warnings = warnings
            )
        )
    }

    private fun eye(side: EyeSide, idx: FaceLandmarkIndices.Eye, f: List<PointF2>): EyeLandmarks {
        val upper = idx.upperLid.map { f[it] }
        val lower = idx.lowerLid.map { f[it] }
        // Upper lid outer→inner, then the lower lid inner→outer without repeating the corners.
        val outline = upper + lower.reversed().drop(1).dropLast(1)
        return EyeLandmarks(
            side = side,
            outline = outline,
            upperLid = upper,
            lowerLid = lower,
            outerCorner = f[idx.outerCorner],
            innerCorner = f[idx.innerCorner],
            irisCenter = f[idx.irisCenter],
            irisRing = idx.irisRing.map { f[it] }
        )
    }

    private fun brow(side: EyeSide, idx: FaceLandmarkIndices.Brow, f: List<PointF2>): EyebrowLandmarks {
        val upper = idx.upper.map { f[it] }
        val lower = idx.lower.map { f[it] }
        return EyebrowLandmarks(side, upper, lower, upper + lower.reversed())
    }

    private fun bounds(points: List<PointF2>) = BoundsF2(
        points.minOf { it.x }, points.minOf { it.y }, points.maxOf { it.x }, points.maxOf { it.y }
    )

    private fun area(b: BoundsF2, w: Int, h: Int): Float = (b.right - b.left) * w * (b.bottom - b.top) * h

    private fun outside(p: PointF2) =
        p.x < -EDGE_TOLERANCE || p.x > 1f + EDGE_TOLERANCE || p.y < -EDGE_TOLERANCE || p.y > 1f + EDGE_TOLERANCE
}
