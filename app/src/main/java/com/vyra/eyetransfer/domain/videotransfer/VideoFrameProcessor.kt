package com.vyra.eyetransfer.domain.videotransfer

import com.vyra.eyetransfer.domain.analysis.EyeSide
import com.vyra.eyetransfer.domain.analysis.HeadPose
import com.vyra.eyetransfer.domain.appearance.AppearanceSettings
import com.vyra.eyetransfer.domain.appearance.FaceAppearanceRenderer
import com.vyra.eyetransfer.domain.appearance.IntArraySurface
import com.vyra.eyetransfer.domain.appearance.ReferenceAppearance
import com.vyra.eyetransfer.domain.eyeshape.EyeAdjustments
import com.vyra.eyetransfer.domain.eyeshape.EyeReshapePlanner
import com.vyra.eyetransfer.domain.eyeshape.EyeShapeComposer
import com.vyra.eyetransfer.domain.eyeshape.GazeMode
import com.vyra.eyetransfer.domain.occlusion.OcclusionComposer
import com.vyra.eyetransfer.domain.occlusion.OcclusionMask
import com.vyra.eyetransfer.domain.transfer.EyeFrame
import com.vyra.eyetransfer.domain.transfer.EyeGeometryPx
import com.vyra.eyetransfer.domain.transfer.EyeTransferEngine
import com.vyra.eyetransfer.domain.transfer.EyeWarpPlan
import com.vyra.eyetransfer.domain.transfer.FaceGeometryPx
import com.vyra.eyetransfer.domain.transfer.PixelPatch
import com.vyra.eyetransfer.domain.transfer.PixelRect
import com.vyra.eyetransfer.domain.transfer.PlanResult
import com.vyra.eyetransfer.domain.transfer.TransferParams
import com.vyra.eyetransfer.domain.transfer.Vec2
import com.vyra.eyetransfer.domain.videotracking.EyeTrackState
import com.vyra.eyetransfer.domain.videotracking.FaceTrackState
import com.vyra.eyetransfer.domain.videotracking.HeadRotation
import com.vyra.eyetransfer.domain.videotracking.TrackStatus
import com.vyra.eyetransfer.domain.videotracking.VideoFaceTracker
import com.vyra.eyetransfer.domain.videotracking.WeightRamp
import kotlin.math.sign

/**
 * Reference Photo analysed ONCE before the video is processed (immutable during rendering).
 * [geometry] in pixels of the Reference photo, [pose] its head pose.
 */
class ReferenceEyeProfile(val geometry: FaceGeometryPx, val pose: HeadPose?)

/** The shape settings shared with Photo Eye Transfer (same [EyeAdjustments] and [GazeMode]). */
data class VideoShapeSettings(
    val gaze: GazeMode = GazeMode.CENTER,
    val adjustments: EyeAdjustments = EyeAdjustments()
)

data class EyeFrameReport(val side: EyeSide, val weight: Double, val occlusionCoverage: Double, val protectedPixels: Int, val rendered: Boolean)

data class FrameReport(val left: EyeFrameReport, val right: EyeFrameReport) {
    val transferred: Boolean get() = left.rendered || right.rendered
    val occluded: Boolean get() = left.occlusionCoverage > 0.05 || right.occlusionCoverage > 0.05
}

/**
 * Eye transfer on one video frame, built ONLY from the Photo Eye Transfer components:
 * [EyeShapeComposer] (shape, Canthal Tilt, manual adjustments, gaze placement),
 * [EyeReshapePlanner.planShape] (warp of the Target's own eye, border pinned) and
 * [EyeTransferEngine] (rendering). Video specifics added here:
 * - blinking: the Reference shape is closed by the Target's own measured openness before composing,
 *   so a blink stays a blink (the Reference never forces an open eye);
 * - head rotation: each eye is composed with the yaw that matches ITS measured foreshortening and
 *   faded by its visibility;
 * - gaze: the Target's eye movement (deviation from its usual position) is kept on top of the chosen
 *   gaze mode, and gaze correction fades out while the lids close;
 * - occlusion: transferred pixels are only written where nothing is in front of the eye;
 * - temporal weights: every eye fades in/out with limited speed.
 * Only SHAPE mode is used for video: pasting Reference texture would show an open eye on every frame.
 */
class VideoFrameProcessor(
    private val reference: ReferenceEyeProfile,
    private val settings: VideoShapeSettings,
    /** When set, the full eye + eyebrow appearance of the Reference is transferred (not only the shape). */
    appearance: ReferenceAppearance? = null,
    private val appearanceSettings: AppearanceSettings = AppearanceSettings()
) {
    private val ramps = mapOf(EyeSide.LEFT to WeightRamp(), EyeSide.RIGHT to WeightRamp())
    private val renderer: FaceAppearanceRenderer? = appearance?.let { FaceAppearanceRenderer(it) }
    private var lastStatus: TrackStatus? = null

    fun process(argb: IntArray, w: Int, h: Int, track: FaceTrackState, occlusion: OcclusionMask?): FrameReport {
        val f = track.features
        if (f == null || track.status == TrackStatus.SEARCHING || track.status == TrackStatus.LOST) {
            // Tracking lost: temporal state (colour field, brow margin) must not leak into the next face.
            renderer?.reset()
            lastStatus = track.status
            return FrameReport(skip(EyeSide.LEFT, track.timeUs), skip(EyeSide.RIGHT, track.timeUs))
        }
        lastStatus = track.status
        val tgt = FaceGeometryPx.from(f, w, h)
        val splitX = (tgt.leftEye.innerCorner.x + tgt.rightEye.innerCorner.x) / 2
        val finals = HashMap<EyeSide, Pair<EyeGeometryPx, Double>>()
        val composedEyes = HashMap<EyeSide, EyeGeometryPx>()
        val weights = HashMap<EyeSide, Double>()
        val reports = HashMap<EyeSide, EyeFrameReport>()
        for (side in listOf(EyeSide.RIGHT, EyeSide.LEFT)) {
            val es = track.eye(side)
            val original = tgt.eye(side)
            val cov = occlusion?.coverage(original.outline + original.irisCenter) ?: 0.0
            val target = if (es == null) 0.0 else
                es.visibility * track.confidence * (1.0 - HeadRotation.smoothstep(0.6, 0.9, cov))
            val weight = ramps.getValue(side).update(target, track.timeUs)
            val composed = if (es != null && weight > MIN_WEIGHT) composeEye(side, tgt, track.pose, es) else null
            if (composed == null) { reports[side] = EyeFrameReport(side, weight, cov, 0, false); continue }
            finals[side] = Pair(lerpEye(original, composed, weight), cov)
            composedEyes[side] = composed
            weights[side] = weight
            reports[side] = EyeFrameReport(side, weight, cov, 0, true)
        }
        if (renderer != null) {
            // Appearance path: lids/lashes/sclera/iris and brows of the Reference. Blink comes from the
            // composed (closed by the Target's openness) lids, rotation from the per-eye weight,
            // occlusion is applied per pixel inside the renderer.
            val occ: ((Double, Double) -> Double)? = occlusion?.let { m -> { x: Double, y: Double -> m.at(x, y) } }
            renderer.render(
                IntArraySurface(argb, w, h), tgt, track.pose, composedEyes, weights, appearanceSettings, occ, TEMPORAL, MIN_COS
            )
            return FrameReport(reports.getValue(EyeSide.LEFT), reports.getValue(EyeSide.RIGHT))
        }
        // Plan every eye and read every source region before anything is written.
        val plans = ArrayList<EyeWarpPlan>(2)
        for ((side, fin) in finals) {
            val original = tgt.eye(side)
            val eyeCenterX = (original.innerCorner.x + original.outerCorner.x) / 2
            when (val p = EyeReshapePlanner.planShape(fin.first, original, w, h, splitX, eyeCenterX < splitX)) {
                is PlanResult.Success -> plans += p.plan
                is PlanResult.Failure -> reports[side] = reports.getValue(side).copy(rendered = false)
            }
        }
        val sources = plans.associate { it.side to copy(argb, w, it.referenceRoi) }
        for (plan in plans) {
            val rect = plan.targetRoi
            val patch = copy(argb, w, rect)
            val before = patch.pixels.copyOf()
            EyeTransferEngine.render(plan, patch, sources.getValue(plan.side), PARAMS)
            val protected = OcclusionComposer.compose(rect, before, patch.pixels, occlusion) { x, y -> plan.field.map(x, y) }
            paste(argb, w, rect, patch.pixels)
            reports[plan.side] = reports.getValue(plan.side).copy(protectedPixels = protected)
        }
        return FrameReport(reports.getValue(EyeSide.LEFT), reports.getValue(EyeSide.RIGHT))
    }

    private fun skip(side: EyeSide, t: Long) = EyeFrameReport(side, ramps.getValue(side).update(0.0, t), 0.0, 0, false)

    /** Composed (weight 1) geometry of one eye for this frame. */
    private fun composeEye(side: EyeSide, tgt: FaceGeometryPx, pose: HeadPose?, es: EyeTrackState): EyeGeometryPx? {
        val openness = es.blink.openness.coerceIn(0.0, MAX_OPENNESS)
        val ref = reference.geometry
        val refScaled = FaceGeometryPx(ref.width, ref.height, closeTo(ref.leftEye, openness), closeTo(ref.rightEye, openness))
        // Pose for this eye: the yaw that explains its measured foreshortening (sign of the head yaw).
        val yaw = VideoFaceTracker.effectiveYawDeg(es.foreshortening) * (pose?.yawDeg?.let { if (it == 0.0) 1.0 else sign(it) } ?: 1.0)
        val eyePose = HeadPose(yaw, pose?.pitchDeg ?: 0.0, pose?.rollDeg ?: 0.0)
        val adj = settings.adjustments
        val main = EyeShapeComposer.compose(tgt, eyePose, refScaled, reference.pose, adj, settings.gaze, MIN_COS) ?: return null
        val eye = main.eye(side).geometry
        if (settings.gaze == GazeMode.PRESERVE_TARGET) return eye
        val natural = EyeShapeComposer.compose(tgt, eyePose, refScaled, reference.pose, adj, GazeMode.PRESERVE_TARGET, MIN_COS)
            ?.eye(side)?.geometry ?: return eye
        val frame = EyeFrame.of(eye.outerCorner, eye.innerCorner, eye.upperLid[MID], eye.lowerLid[MID]) ?: return eye
        val lMode = frame.toLocal(eye.irisCenter)
        val lNat = frame.toLocal(natural.irisCenter)
        // Keep the Target's eye movements around the chosen gaze position.
        val dev = es.gaze.deviation
        val moved = Vec2((lMode.x + dev.x).coerceIn(-MAX_IRIS_X, MAX_IRIS_X), (lMode.y + dev.y).coerceIn(-MAX_IRIS_Y, MAX_IRIS_Y))
        // While the lids close, the iris follows the Target's own (hidden) iris instead of being moved.
        val g = HeadRotation.smoothstep(GAZE_FADE_CLOSED, GAZE_FADE_OPEN, openness)
        val l = lNat + (moved - lNat) * g
        return EyeGeometryPx(side, eye.upperLid, eye.lowerLid, frame.toWorld(l), eye.irisRadius, eye.browPoints)
    }

    companion object {
        const val MIN_WEIGHT = 0.01
        /** Share of the previous frame kept in the appearance colour field / brow margin (temporal stability). */
        const val TEMPORAL = 0.6
        const val MAX_OPENNESS = 1.15
        const val MIN_COS = 0.10
        const val MAX_IRIS_X = 0.30
        const val MAX_IRIS_Y = 0.12
        const val GAZE_FADE_CLOSED = 0.35
        const val GAZE_FADE_OPEN = 0.70
        private const val MID = 4
        val PARAMS = TransferParams(strength = 1f, matchColor = false, matchTexture = false)

        /** Lids pulled towards the corner chord by [openness] (1 = unchanged, 0 = closed line). */
        fun closeTo(e: EyeGeometryPx, openness: Double): EyeGeometryPx {
            val o = openness.coerceIn(0.0, MAX_OPENNESS)
            val a = e.outerCorner; val b = e.innerCorner
            val d = b - a
            val len2 = d.dot(d)
            fun sq(p: Vec2): Vec2 {
                if (len2 <= 0.0) return p
                val t = (p - a).dot(d) / len2
                val c = a + d * t
                return c + (p - c) * o
            }
            return EyeGeometryPx(e.side, e.upperLid.map(::sq), e.lowerLid.map(::sq), e.irisCenter, e.irisRadius, e.browPoints)
        }

        fun lerpEye(a: EyeGeometryPx, b: EyeGeometryPx, t: Double): EyeGeometryPx {
            fun l(p: Vec2, q: Vec2) = p + (q - p) * t
            return EyeGeometryPx(
                a.side, a.upperLid.zip(b.upperLid, ::l), a.lowerLid.zip(b.lowerLid, ::l),
                l(a.irisCenter, b.irisCenter), a.irisRadius + (b.irisRadius - a.irisRadius) * t, a.browPoints
            )
        }

        fun copy(argb: IntArray, w: Int, r: PixelRect): PixelPatch {
            val px = IntArray(r.width * r.height)
            for (j in 0 until r.height) System.arraycopy(argb, (r.top + j) * w + r.left, px, j * r.width, r.width)
            return PixelPatch(r, px)
        }

        fun paste(argb: IntArray, w: Int, r: PixelRect, px: IntArray) {
            for (j in 0 until r.height) System.arraycopy(px, j * r.width, argb, (r.top + j) * w + r.left, r.width)
        }
    }
}
