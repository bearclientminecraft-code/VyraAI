package com.vyra.eyetransfer.domain.eyeanalysis

import com.vyra.eyetransfer.domain.analysis.EyeSide
import com.vyra.eyetransfer.domain.analysis.HeadPose
import com.vyra.eyetransfer.domain.transfer.EyeGeometryPx
import com.vyra.eyetransfer.domain.transfer.FaceGeometryPx
import com.vyra.eyetransfer.domain.transfer.Vec2
import kotlin.math.cos
import kotlin.math.max

/**
 * Coordinate system of the FACE (not of the photo), in pixels of one bitmap:
 * - origin halfway between the two inner eye corners (medial canthi);
 * - x axis along the intercanthal line, pointing to the subject's LEFT eye;
 * - y axis perpendicular to it, pointing UP the face (towards the brows), whatever the head roll;
 * - x is divided by cos(yaw) and y by cos(pitch) to undo the foreshortening of a turned head.
 * Every measurement (canthal tilt, widths, iris position) is taken in this system, never against the
 * photo edges, so a tilted or rotated photo gives the same values as an upright one.
 */
class FaceFrame(
    val origin: Vec2,
    /** Unit vector in image pixels towards the subject's left eye. */
    val xAxis: Vec2,
    /** Unit vector in image pixels pointing up the face. */
    val yAxis: Vec2,
    val yawCos: Double,
    val pitchCos: Double
) {
    /** Image pixel -> face coordinates (perspective-corrected pixels). */
    fun toFace(p: Vec2): Vec2 {
        val d = p - origin
        return Vec2(d.dot(xAxis) / yawCos, d.dot(yAxis) / pitchCos)
    }

    /** Face coordinates -> image pixel. */
    fun toImage(f: Vec2): Vec2 = origin + xAxis * (f.x * yawCos) + yAxis * (f.y * pitchCos)

    /** Sign that turns face x into "lateral" (away from the nose) for an eye of [side]. */
    fun lateralSign(side: EyeSide): Double = if (side == EyeSide.LEFT) 1.0 else -1.0

    /** Face coordinates with x replaced by the lateral coordinate of [side] (outward positive). */
    fun toLateral(p: Vec2, side: EyeSide): Vec2 = toFace(p).let { Vec2(it.x * lateralSign(side), it.y) }

    fun fromLateral(l: Vec2, side: EyeSide): Vec2 = toImage(Vec2(l.x * lateralSign(side), l.y))

    /** Angle of the face's horizontal axis in the photo (head roll), degrees, clockwise positive. */
    val rollDegrees: Double get() = Math.toDegrees(kotlin.math.atan2(xAxis.y, xAxis.x))

    companion object {
        /** Foreshortening corrections are limited to 45 degrees; beyond that the photo is rejected anyway. */
        const val MIN_COS = 0.7071

        /**
         * [minCos]: smallest accepted cosine of yaw/pitch. Photos keep the 45 degree limit; video passes
         * a much smaller value so that strongly turned heads are corrected instead of under-corrected.
         */
        fun of(face: FaceGeometryPx, pose: HeadPose? = null, minCos: Double = MIN_COS): FaceFrame? {
            val ri = face.rightEye.innerCorner
            val li = face.leftEye.innerCorner
            val d = li - ri
            val len = d.length()
            if (!(len > 1e-6)) return null
            val x = d * (1.0 / len)
            var up = Vec2(x.y, -x.x)
            // Point "up" towards the brows (also correct for mirrored photos).
            val eyesMid = (eyeCenter(face.leftEye) + eyeCenter(face.rightEye)) * 0.5
            val brows = face.leftEye.browPoints + face.rightEye.browPoints
            val upRef = if (brows.isNotEmpty()) {
                Vec2(brows.sumOf { it.x } / brows.size, brows.sumOf { it.y } / brows.size) - eyesMid
            } else {
                Vec2(0.0, -1.0)
            }
            if (up.dot(upRef) < 0.0) up = up * -1.0
            val yawCos = pose?.let { max(minCos, cos(Math.toRadians(it.yawDeg))) } ?: 1.0
            val pitchCos = pose?.let { max(minCos, cos(Math.toRadians(it.pitchDeg))) } ?: 1.0
            return FaceFrame((ri + li) * 0.5, x, up, yawCos, pitchCos)
        }

        private fun eyeCenter(e: EyeGeometryPx) = (e.outerCorner + e.innerCorner) * 0.5
    }
}
