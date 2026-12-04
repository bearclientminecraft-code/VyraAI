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

    /** Face-oval sides, forehead and chin of the 478-point mesh (used for head pose). */
    const val RIGHT_CHEEK = 234
    const val LEFT_CHEEK = 454
    const val FOREHEAD = 10
    const val CHIN = 152

    /**
     * [depths]: per face, the model's relative z of every landmark (same order as [faces], in units of
     * the image width). When present, head pose is estimated; it never changes the 2D landmarks.
     */
    fun extract(
        faces: List<List<PointF2>>,
        imageWidth: Int,
        imageHeight: Int,
        depths: List<List<Float>>? = null
    ): AnalysisResult {
        if (imageWidth <= 0 || imageHeight <= 0) return AnalysisResult.Failure(AnalysisFailure.IMAGE_UNREADABLE)
        if (faces.isEmpty()) return AnalysisResult.Failure(AnalysisFailure.NO_FACE)
        // Without the refined mesh there are no iris points; refuse instead of guessing.
        val usable = faces.filter { it.size >= FaceLandmarkIndices.LANDMARK_COUNT }
        if (usable.isEmpty() || usable.any { f -> f.any { !it.x.isFinite() || !it.y.isFinite() } }) {
            return AnalysisResult.Failure(AnalysisFailure.DETECTION_FAILED)
        }

        val face = usable.maxByOrNull { area(bounds(it), imageWidth, imageHeight) }!!
        val faceIndex = faces.indexOf(face)
        val pose = depths?.getOrNull(faceIndex)?.let { z -> headPose(face, z, imageWidth, imageHeight) }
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
                warnings = warnings,
                headPose = pose
            )
        )
    }

    /**
     * Head pose from 3D landmarks: yaw from the depth difference across the cheek-to-cheek line,
     * pitch from the depth difference along forehead-to-chin, roll from the 2D cheek line.
     */
    fun headPose(face: List<PointF2>, z: List<Float>, imageWidth: Int, imageHeight: Int): HeadPose? {
        if (z.size < LANDMARK_MIN || face.size < LANDMARK_MIN) return null
        if (z.any { !it.isFinite() }) return null
        val w = imageWidth.toDouble()
        val h = imageHeight.toDouble()
        val r = face[RIGHT_CHEEK]; val l = face[LEFT_CHEEK]
        val dx = (l.x - r.x) * w
        val dy = (l.y - r.y) * h
        val dz = (z[LEFT_CHEEK] - z[RIGHT_CHEEK]) * w
        val horiz = Math.hypot(dx, dy)
        // Exact profile: the cheeks project onto one point; yaw is +-90 by the depth difference.
        if (horiz < 1e-6 && kotlin.math.abs(dz) < 1e-6) return null
        val yaw = Math.toDegrees(Math.atan2(dz, horiz))
        val roll = if (horiz < 1e-6) 0.0 else Math.toDegrees(Math.atan2(dy, dx))
        val t = face[FOREHEAD]; val c = face[CHIN]
        val vy = Math.hypot((c.x - t.x) * w, (c.y - t.y) * h)
        val vz = (z[FOREHEAD] - z[CHIN]) * w
        val pitch = if (vy > 1e-6) Math.toDegrees(Math.atan2(vz, vy)) else 0.0
        return HeadPose(yaw, pitch, roll)
    }

    private const val LANDMARK_MIN = 455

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
