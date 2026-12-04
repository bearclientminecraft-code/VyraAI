package com.vyra.eyetransfer.domain.videotracking

import com.vyra.eyetransfer.domain.analysis.AnalysisResult
import com.vyra.eyetransfer.domain.analysis.EyeSide
import com.vyra.eyetransfer.domain.analysis.FaceFeatureExtractor
import com.vyra.eyetransfer.domain.analysis.FaceFeatures
import com.vyra.eyetransfer.domain.analysis.FaceLandmarkIndices
import com.vyra.eyetransfer.domain.analysis.HeadPose
import com.vyra.eyetransfer.domain.analysis.PointF2
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** One face found by the landmark model in one frame: 478 normalized points and relative depths. */
class RawFace(val points: List<PointF2>, val depths: List<Float>?)

enum class TrackStatus {
    /** No face has been accepted yet. */
    SEARCHING,
    /** The target face was measured in this frame. */
    TRACKING,
    /** Not measured in this frame; the last reliable state is kept for a short time only. */
    HOLDING,
    /** Lost for longer than the hold time: nothing is transferred. */
    LOST
}

/** Per-eye state of one frame. */
data class EyeTrackState(
    val side: EyeSide,
    /** 0..1: how much of the eye the camera can see (head rotation, nose, degenerate projection). */
    val visibility: Double,
    /** Horizontal foreshortening of this eye (1 = frontal), measured from the track, not assumed. */
    val foreshortening: Double,
    val blink: BlinkSample,
    val gaze: GazeSample
)

data class FaceTrackState(
    val timeUs: Long,
    val status: TrackStatus,
    /** Filtered landmarks of the target face (null when nothing may be transferred). */
    val features: FaceFeatures?,
    /** Filtered head pose (null when unknown). */
    val pose: HeadPose?,
    val confidence: Double,
    val left: EyeTrackState?,
    val right: EyeTrackState?,
    /** True in the frame where the face was found again after being lost. */
    val reacquired: Boolean,
    val facesInFrame: Int
) {
    fun eye(side: EyeSide) = if (side == EyeSide.LEFT) left else right
}

data class TrackerConfig(
    /** 0..1, Temporal Smoothing setting. */
    val smoothing: Double = 0.6,
    /** How long the last measurement may be reused when the face is not found. */
    val holdUs: Long = 150_000,
    /** Max. normalized centre jump per second still accepted as the same face. */
    val maxSpeedFacesPerSec: Double = 6.0
)

/**
 * Follows ONE person through a video. MediaPipe in VIDEO mode already tracks between frames (it
 * runs the full face detector only when its own tracking fails); this class adds:
 * - stable identity: the first (largest) face is the target; later frames pick the candidate that
 *   continues its motion, never a random other face, and a face far away from the last position is
 *   only accepted after the target has been lost for [REACQUIRE_ANY_US] and is the only face;
 * - temporal filtering of all landmarks and of the head pose (One Euro, per landmark group);
 * - hold/lost handling: old landmarks are reused for at most [TrackerConfig.holdUs];
 * - per-eye visibility, foreshortening, blink and gaze state.
 */
class VideoFaceTracker(private val config: TrackerConfig = TrackerConfig()) {
    private val lmFilter = LandmarkTemporalFilter(::tuningOf, config.smoothing)
    private val poseCutoff = 1.5 / config.smoothing.coerceIn(0.05, 1.0)
    private val yawF = OneEuroFilter(poseCutoff, 0.05)
    private val pitchF = OneEuroFilter(poseCutoff, 0.05)
    private val rollF = OneEuroFilter(poseCutoff, 0.05)
    private val blink = mapOf(EyeSide.LEFT to BlinkTracker(), EyeSide.RIGHT to BlinkTracker())
    private val gaze = mapOf(EyeSide.LEFT to GazeTracker(), EyeSide.RIGHT to GazeTracker())
    /** Eye width / face height of each eye measured on near-frontal frames. */
    private val frontalRatio = HashMap<EyeSide, Double>()

    private var lastCenter: PointF2? = null
    private var lastSize = 0.0
    private var lastSeenUs = Long.MIN_VALUE
    private var lastState: FaceTrackState? = null
    private var everTracked = false
    var reacquisitions = 0
        private set

    val blinkCount: Int get() = blink.values.sumOf { it.blinks }
    val bothEyeBlinks: Int get() = min(blink.getValue(EyeSide.LEFT).blinks, blink.getValue(EyeSide.RIGHT).blinks)

    fun update(faces: List<RawFace>, imageWidth: Int, imageHeight: Int, timeUs: Long): FaceTrackState {
        val usable = faces.filter { it.points.size >= FaceLandmarkIndices.LANDMARK_COUNT && it.points.all { p -> p.x.isFinite() && p.y.isFinite() } }
        val chosen = select(usable, timeUs)
        if (chosen == null) return missing(timeUs, usable.size)

        val wasLost = everTracked && (timeUs - lastSeenUs > config.holdUs)
        if (wasLost) {
            reacquisitions++
            lmFilter.reset(); yawF.reset(); pitchF.reset(); rollF.reset()
        }
        everTracked = true
        val box = bounds(chosen.points)
        lastCenter = PointF2((box[0] + box[2]) / 2, (box[1] + box[3]) / 2)
        lastSize = max(box[2] - box[0], box[3] - box[1]).toDouble()
        lastSeenUs = timeUs

        // Filter in pixels so the filter parameters are resolution independent (velocity / face height).
        val faceH = hypot(
            ((chosen.points[FaceFeatureExtractor.CHIN].x - chosen.points[FaceFeatureExtractor.FOREHEAD].x) * imageWidth).toDouble(),
            ((chosen.points[FaceFeatureExtractor.CHIN].y - chosen.points[FaceFeatureExtractor.FOREHEAD].y) * imageHeight).toDouble()
        ).coerceAtLeast(1.0)
        val raw = DoubleArray(chosen.points.size * 2)
        chosen.points.forEachIndexed { i, p -> raw[2 * i] = p.x.toDouble() * imageWidth; raw[2 * i + 1] = p.y.toDouble() * imageHeight }
        val f = lmFilter.filter(raw, timeUs, faceH)
        val filtered = List(chosen.points.size) { i -> PointF2((f[2 * i] / imageWidth).toFloat(), (f[2 * i + 1] / imageHeight).toFloat()) }

        val rawPose = chosen.depths?.let { FaceFeatureExtractor.headPose(chosen.points, it, imageWidth, imageHeight) }
        val pose = if (config.smoothing <= 0.0) rawPose else rawPose?.let {
            HeadPose(yawF.filter(it.yawDeg, timeUs), pitchF.filter(it.pitchDeg, timeUs), rollF.filter(it.rollDeg, timeUs))
        }
        // Extract with the filtered points (the depth list is only needed for the pose computed above).
        val features = when (val r = FaceFeatureExtractor.extract(listOf(filtered), imageWidth, imageHeight)) {
            is AnalysisResult.Success -> FaceFeatures(
                r.features.imageWidth, r.features.imageHeight, usable.size, r.features.faceBounds,
                r.features.leftEye, r.features.rightEye, r.features.leftEyebrow, r.features.rightEyebrow,
                r.features.warnings, pose
            )
            is AnalysisResult.Failure -> null // e.g. eyes outside the frame
        }
        if (features == null) return missing(timeUs, usable.size, measuredButUnusable = true)

        val faceHeightPx = faceHeight(filtered, imageWidth, imageHeight, pose)
        val eyes = EyeSide.values().associateWith { side ->
            eyeState(side, features, filtered, imageWidth, imageHeight, faceHeightPx, pose, timeUs)
        }
        val confidence = TrackingConfidence.measured(features, imageWidth, imageHeight, usable.size, wasLost)
        val state = FaceTrackState(
            timeUs, TrackStatus.TRACKING, features, pose, confidence,
            eyes.getValue(EyeSide.LEFT), eyes.getValue(EyeSide.RIGHT), wasLost, usable.size
        )
        lastState = state
        return state
    }

    private fun missing(timeUs: Long, faces: Int, measuredButUnusable: Boolean = false): FaceTrackState {
        val last = lastState
        if (!everTracked || last == null) {
            return FaceTrackState(timeUs, TrackStatus.SEARCHING, null, null, 0.0, null, null, false, faces)
        }
        val age = timeUs - lastSeenUs.let { if (measuredButUnusable) last.timeUs else it }
        return if (age in 0..config.holdUs) {
            FaceTrackState(
                timeUs, TrackStatus.HOLDING, last.features, last.pose,
                TrackingConfidence.held(last.confidence, age, config.holdUs), last.left, last.right, false, faces
            )
        } else {
            FaceTrackState(timeUs, TrackStatus.LOST, null, null, 0.0, null, null, false, faces)
        }
    }

    /** Identity: continue the current target, never jump to another person. */
    private fun select(faces: List<RawFace>, timeUs: Long): RawFace? {
        if (faces.isEmpty()) return null
        val c = lastCenter
        if (c == null) return faces.maxByOrNull { b -> bounds(b.points).let { (it[2] - it[0]) * (it[3] - it[1]) } }
        val dt = ((timeUs - lastSeenUs).coerceAtLeast(1)) / 1e6
        val allowed = lastSize * (0.35 + config.maxSpeedFacesPerSec * dt)
        val scored = faces.map { face ->
            val b = bounds(face.points)
            val center = PointF2((b[0] + b[2]) / 2, (b[1] + b[3]) / 2)
            val size = max(b[2] - b[0], b[3] - b[1]).toDouble()
            val d = hypot((center.x - c.x).toDouble(), (center.y - c.y).toDouble())
            val sizeRatio = if (lastSize > 0) max(size / lastSize, lastSize / size) else 1.0
            Triple(face, d, sizeRatio)
        }
        val best = scored.filter { it.second <= allowed && it.third < 1.8 }.minByOrNull { it.second }
        if (best != null) return best.first
        // Far from the last position: only after a long loss and when there is no other candidate.
        val lostFor = timeUs - lastSeenUs
        return if (lostFor >= REACQUIRE_ANY_US && faces.size == 1) faces[0] else null
    }

    private fun eyeState(
        side: EyeSide, features: FaceFeatures, pts: List<PointF2>, w: Int, h: Int,
        faceHeightPx: Double, pose: HeadPose?, timeUs: Long
    ): EyeTrackState {
        val eye = if (side == EyeSide.LEFT) features.leftEye else features.rightEye
        val eyeW = hypot(((eye.outerCorner.x - eye.innerCorner.x) * w).toDouble(), ((eye.outerCorner.y - eye.innerCorner.y) * h).toDouble())
        val ratio = eyeW / faceHeightPx
        val yaw = pose?.yawDeg ?: 0.0
        if (abs(yaw) < FRONTAL_DEG && ratio > 0) {
            val old = frontalRatio[side]
            frontalRatio[side] = if (old == null) ratio else old + (ratio - old) * 0.05
        }
        val fs = frontalRatio[side]?.let { (ratio / it).coerceIn(0.02, 1.2) } ?: cos(Math.toRadians(yaw)).coerceIn(0.02, 1.0)
        val gap = hypot(
            ((eye.upperLid[MID].x - eye.lowerLid[MID].x) * w).toDouble(), ((eye.upperLid[MID].y - eye.lowerLid[MID].y) * h).toDouble()
        ) / faceHeightPx
        val b = blink.getValue(side).update(gap, timeUs)
        val g = gaze.getValue(side).update(eye, w, h, b.openness, timeUs)
        val vis = HeadRotation.eyeVisibility(side, yaw, fs, eyeW, pts, w, h)
        return EyeTrackState(side, vis, fs, b, g)
    }

    companion object {
        const val REACQUIRE_ANY_US = 1_000_000L
        const val FRONTAL_DEG = 15.0
        private const val MID = 4
        private val IRIS = (468..477).toSet()
        private val LIDS = (FaceLandmarkIndices.LEFT_EYE.upperLid + FaceLandmarkIndices.LEFT_EYE.lowerLid +
            FaceLandmarkIndices.RIGHT_EYE.upperLid + FaceLandmarkIndices.RIGHT_EYE.lowerLid).toSet() -
            setOf(33, 133, 263, 362)
        private val CORNERS = setOf(33, 133, 263, 362)

        fun tuningOf(i: Int): FilterTuning = when (i) {
            in IRIS -> LandmarkTemporalFilter.IRIS
            in LIDS -> LandmarkTemporalFilter.LIDS
            in CORNERS -> LandmarkTemporalFilter.CORNERS
            else -> LandmarkTemporalFilter.FACE
        }

        fun bounds(p: List<PointF2>): FloatArray =
            floatArrayOf(p.minOf { it.x }, p.minOf { it.y }, p.maxOf { it.x }, p.maxOf { it.y })

        /** Forehead-to-chin distance corrected for pitch: a face scale that does not change with yaw. */
        fun faceHeight(p: List<PointF2>, w: Int, h: Int, pose: HeadPose?): Double {
            val a = p[FaceFeatureExtractor.FOREHEAD]; val c = p[FaceFeatureExtractor.CHIN]
            val d = hypot(((a.x - c.x) * w).toDouble(), ((a.y - c.y) * h).toDouble())
            val pc = pose?.let { cos(Math.toRadians(it.pitchDeg)).coerceIn(0.5, 1.0) } ?: 1.0
            return (d / pc).coerceAtLeast(1.0)
        }

        /** Yaw that produces the measured foreshortening (used per eye by the frame processor). */
        fun effectiveYawDeg(foreshortening: Double): Double = Math.toDegrees(acos(foreshortening.coerceIn(0.02, 1.0)))
    }
}
