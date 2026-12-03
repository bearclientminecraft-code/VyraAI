package com.vyra.eyetransfer.domain.eyeanalysis

import com.vyra.eyetransfer.domain.analysis.EyeSide
import com.vyra.eyetransfer.domain.analysis.FaceFeatures
import com.vyra.eyetransfer.domain.analysis.HeadPose
import com.vyra.eyetransfer.domain.transfer.EyeGeometryPx
import com.vyra.eyetransfer.domain.transfer.FaceGeometryPx
import com.vyra.eyetransfer.domain.transfer.Vec2
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.max
import kotlin.math.min

/** Measurements of one eye. All lengths in perspective-corrected pixels of the analysed bitmap. */
data class EyeMetrics(
    val side: EyeSide,
    /** Angle of the inner->outer corner line against the face's horizontal axis; + = outer corner higher. */
    val canthalTiltDeg: Double,
    /** Angle of the inner->outer corner line against the photo's horizontal; + = outer corner higher in the photo (includes head roll). */
    val eyeAxisInPhotoDeg: Double,
    /** Corner-to-corner distance. */
    val widthPx: Double,
    /** Largest lid gap measured along the face's vertical axis. */
    val heightPx: Double,
    val aspectRatio: Double,
    val widthMm: Double,
    val heightMm: Double,
    val irisRadiusPx: Double,
    /** Iris centre relative to the opening: x -1 (nasal corner) .. +1 (outer corner); y -1 (lower lid) .. +1 (upper lid). */
    val irisPosition: Vec2,
    /** Gaze of this eye, degrees: x + = towards the subject's left, y + = up. */
    val gazeDeg: Vec2,
    /** Gap between the brow's lower edge and the top of the upper lid, in eye widths (+ = brow above). */
    val browGap: Double
)

enum class GazeLabel { CENTER, SUBJECT_LEFT, SUBJECT_RIGHT, UP, DOWN }

data class FaceEyeAnalysis(
    val left: EyeMetrics,
    val right: EyeMetrics,
    /** Mean canthal tilt of both eyes. */
    val canthalTiltDeg: Double,
    /** Distance between the iris centres (pupillary distance). */
    val interocularPx: Double,
    val interocularMm: Double,
    /** Distance between the inner corners. */
    val intercanthalPx: Double,
    /** 100 = both eyes identical in tilt, width, height and iris position. */
    val symmetryPercent: Double,
    val gazeDeg: Vec2,
    val gazeLabel: GazeLabel,
    val headPose: HeadPose?,
    /** Head roll from the intercanthal line, degrees. */
    val faceRollDeg: Double,
    /** Landmark-consistency score 0..100 (the detector itself reports no per-face score). */
    val confidencePercent: Double,
    val millimetresPerPixel: Double
) {
    fun eye(side: EyeSide) = if (side == EyeSide.LEFT) left else right
}

/**
 * Computes every displayed measurement from real landmarks. Millimetres use the anatomical constant of
 * a ~11.7 mm horizontal visible iris diameter; gaze uses a ~12 mm eyeball radius. Both are population
 * averages, so mm values and gaze angles are estimates.
 */
object EyeAnalyzer {
    const val IRIS_DIAMETER_MM = 11.7
    const val EYEBALL_RADIUS_MM = 12.0
    const val GAZE_CENTER_DEG = 6.0

    fun analyze(features: FaceFeatures): FaceEyeAnalysis? =
        analyze(FaceGeometryPx.from(features, features.imageWidth, features.imageHeight), features.headPose)

    fun analyze(face: FaceGeometryPx, pose: HeadPose?): FaceEyeAnalysis? {
        val frame = FaceFrame.of(face, pose) ?: return null
        // Iris radius in face units (average of both eyes, perspective corrected approximately).
        val scale = kotlin.math.sqrt(frame.yawCos * frame.pitchCos)
        val irisR = (face.leftEye.irisRadius + face.rightEye.irisRadius) / 2.0 / scale
        if (!(irisR > 0.0)) return null
        val mmPerPx = IRIS_DIAMETER_MM / (2.0 * irisR)
        val l = eye(face.leftEye, frame, mmPerPx) ?: return null
        val r = eye(face.rightEye, frame, mmPerPx) ?: return null
        val iod = frame.toFace(face.leftEye.irisCenter).let { a -> frame.toFace(face.rightEye.irisCenter).let { b -> a.distanceTo(b) } }
        val icd = frame.toFace(face.leftEye.innerCorner).distanceTo(frame.toFace(face.rightEye.innerCorner))
        val gaze = Vec2((l.gazeDeg.x + r.gazeDeg.x) / 2, (l.gazeDeg.y + r.gazeDeg.y) / 2)
        return FaceEyeAnalysis(
            left = l, right = r,
            canthalTiltDeg = (l.canthalTiltDeg + r.canthalTiltDeg) / 2,
            interocularPx = iod, interocularMm = iod * mmPerPx, intercanthalPx = icd,
            symmetryPercent = symmetry(l, r),
            gazeDeg = gaze, gazeLabel = gazeLabel(gaze),
            headPose = pose, faceRollDeg = frame.rollDegrees,
            confidencePercent = confidence(face, l, r, iod),
            millimetresPerPixel = mmPerPx
        )
    }

    /** Canthal tilt of one eye in a face frame: + when the outer corner is higher than the inner one. */
    fun canthalTilt(eye: EyeGeometryPx, frame: FaceFrame): Double {
        val i = frame.toLateral(eye.innerCorner, eye.side)
        val o = frame.toLateral(eye.outerCorner, eye.side)
        return Math.toDegrees(atan2(o.y - i.y, o.x - i.x))
    }

    private fun eye(e: EyeGeometryPx, frame: FaceFrame, mmPerPx: Double): EyeMetrics? {
        val inner = frame.toLateral(e.innerCorner, e.side)
        val outer = frame.toLateral(e.outerCorner, e.side)
        val width = inner.distanceTo(outer)
        if (!(width > 0.0)) return null
        val up = e.upperLid.map { frame.toLateral(it, e.side) }
        val lo = e.lowerLid.map { frame.toLateral(it, e.side) }
        var height = 0.0
        for (k in 1 until up.size - 1) height = max(height, up[k].y - lo[k].y)
        val iris = frame.toLateral(e.irisCenter, e.side)
        val mid = (inner + outer) * 0.5
        val ix = ((iris.x - mid.x) / (width / 2)).coerceIn(-1.5, 1.5)
        val uy = interpolate(up, iris.x)
        val ly = interpolate(lo, iris.x)
        val half = (uy - ly) / 2
        val iy = if (half > 1e-6) ((iris.y - (uy + ly) / 2) / half).coerceIn(-1.5, 1.5) else 0.0
        // Gaze: iris displacement from the opening centre on a sphere of EYEBALL_RADIUS.
        val rPx = EYEBALL_RADIUS_MM / mmPerPx
        val dxLat = iris.x - mid.x
        val dy = iris.y - (uy + ly) / 2
        val gx = Math.toDegrees(asin((dxLat / rPx).coerceIn(-1.0, 1.0))) * frame.lateralSign(e.side)
        val gy = Math.toDegrees(asin((dy / rPx).coerceIn(-1.0, 1.0)))
        val tilt = Math.toDegrees(atan2(outer.y - inner.y, outer.x - inner.x))
        // Same line against the photo's horizontal: + = outer corner higher in the photo (includes head roll).
        val axis = (e.outerCorner - e.innerCorner).let { d -> Math.toDegrees(atan2(-d.y, abs(d.x))) }
        val brows = e.browPoints.map { frame.toLateral(it, e.side) }
        val browGap = if (brows.isNotEmpty()) {
            val lidTop = up.maxOf { it.y }
            val browBottom = brows.minOf { it.y }
            (browBottom - lidTop) / width
        } else Double.NaN
        return EyeMetrics(
            side = e.side, canthalTiltDeg = tilt, eyeAxisInPhotoDeg = axis,
            widthPx = width, heightPx = height, aspectRatio = height / width,
            widthMm = width * mmPerPx, heightMm = height * mmPerPx,
            irisRadiusPx = e.irisRadius, irisPosition = Vec2(ix, iy),
            gazeDeg = Vec2(gx, gy), browGap = browGap
        )
    }

    /** y of a lid polyline (lateral coordinates, any x order) at lateral x; clamped at the ends. */
    fun interpolate(lid: List<Vec2>, x: Double): Double {
        val pts = lid.sortedBy { it.x }
        if (x <= pts.first().x) return pts.first().y
        if (x >= pts.last().x) return pts.last().y
        for (k in 0 until pts.size - 1) {
            val a = pts[k]; val b = pts[k + 1]
            if (x >= a.x && x <= b.x) {
                val t = if (b.x - a.x > 1e-12) (x - a.x) / (b.x - a.x) else 0.0
                return a.y + (b.y - a.y) * t
            }
        }
        return pts.last().y
    }

    fun symmetry(l: EyeMetrics, r: EyeMetrics): Double {
        fun rel(a: Double, b: Double) = abs(a - b) / max(1e-9, (abs(a) + abs(b)) / 2)
        val penalties = listOf(
            min(1.0, rel(l.widthPx, r.widthPx) / 0.25),
            min(1.0, rel(l.heightPx, r.heightPx) / 0.40),
            min(1.0, abs(l.canthalTiltDeg - r.canthalTiltDeg) / 10.0),
            min(1.0, abs(l.irisPosition.y - r.irisPosition.y) / 0.8)
        )
        return 100.0 * (1.0 - penalties.average())
    }

    fun gazeLabel(g: Vec2): GazeLabel = when {
        abs(g.x) < GAZE_CENTER_DEG && abs(g.y) < GAZE_CENTER_DEG -> GazeLabel.CENTER
        abs(g.x) >= abs(g.y) -> if (g.x > 0) GazeLabel.SUBJECT_LEFT else GazeLabel.SUBJECT_RIGHT
        else -> if (g.y > 0) GazeLabel.UP else GazeLabel.DOWN
    }

    /**
     * Consistency of the detection: iris radii of both eyes agree, irises lie inside their openings,
     * both eyes have plausible proportions, and the face is large enough. 100 = fully consistent.
     */
    fun confidence(face: FaceGeometryPx, l: EyeMetrics, r: EyeMetrics, iodPx: Double): Double {
        val irisAgree = 1.0 - min(1.0, abs(face.leftEye.irisRadius - face.rightEye.irisRadius) /
            max(1e-9, (face.leftEye.irisRadius + face.rightEye.irisRadius) / 2) / 0.4)
        val inside = listOf(l, r).count { abs(it.irisPosition.x) <= 1.0 && abs(it.irisPosition.y) <= 1.2 } / 2.0
        val shape = listOf(l, r).count { it.aspectRatio in 0.12..0.65 && it.widthPx / iodPx in 0.35..0.75 } / 2.0
        val size = min(1.0, iodPx / 120.0)
        return 100.0 * (0.3 * irisAgree + 0.25 * inside + 0.25 * shape + 0.2 * size)
    }
}
