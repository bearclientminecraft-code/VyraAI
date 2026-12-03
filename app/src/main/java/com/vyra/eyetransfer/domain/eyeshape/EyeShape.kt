package com.vyra.eyetransfer.domain.eyeshape

import com.vyra.eyetransfer.domain.analysis.EyeSide
import com.vyra.eyetransfer.domain.eyeanalysis.FaceFrame
import com.vyra.eyetransfer.domain.transfer.EyeGeometryPx
import com.vyra.eyetransfer.domain.transfer.Vec2
import kotlin.math.atan
import kotlin.math.tan

/**
 * Shape of one eye, separated from its position, size, tilt and gaze.
 *
 * Canonical coordinates: x is lateral (inner corner -0.5, outer corner +0.5), y points up the face,
 * unit = horizontal corner-to-corner extent. The canthal tilt is removed as a vertical SHEAR
 * (y -= x * tan(tilt)), not a rotation, so re-applying a different tilt raises or lowers the outer
 * corner and the lateral parts of both lids while the inner corner stays fixed — the eye area is
 * never simply rotated.
 */
class EyeShape(
    val side: EyeSide,
    val tiltDeg: Double,
    /** Horizontal (lateral) corner extent in face pixels. */
    val width: Double,
    /** Upper lid, outer -> inner (same order as the landmarks), canonical. */
    val upper: List<Vec2>,
    /** Lower lid, outer -> inner, canonical. */
    val lower: List<Vec2>,
    /** Iris centre, canonical. */
    val iris: Vec2,
    /** Iris radius in canonical units (radius / width). */
    val irisRadius: Double,
    /** Inner corner in lateral face coordinates (the anatomical anchor of the eye). */
    val innerCorner: Vec2
) {
    /** Iris height between the lids at its x: 0 = on the lower lid, 1 = on the upper lid. */
    val irisLidFraction: Double
        get() {
            val u = lidY(upper, iris.x); val l = lidY(lower, iris.x)
            return if (u - l > 1e-9) (iris.y - l) / (u - l) else 0.5
        }

    companion object {
        fun of(eye: EyeGeometryPx, frame: FaceFrame): EyeShape? {
            val li = frame.toLateral(eye.innerCorner, eye.side)
            val lo = frame.toLateral(eye.outerCorner, eye.side)
            val w = lo.x - li.x
            if (!(w > 1e-6)) return null
            val t = (lo.y - li.y) / w
            val mid = (li + lo) * 0.5
            fun canon(p: Vec2): Vec2 {
                val q = frame.toLateral(p, eye.side)
                val x = (q.x - mid.x) / w
                return Vec2(x, (q.y - mid.y) / w - x * t)
            }
            val scale = kotlin.math.sqrt(frame.yawCos * frame.pitchCos)
            return EyeShape(
                side = eye.side,
                tiltDeg = Math.toDegrees(atan(t)),
                width = w,
                upper = eye.upperLid.map(::canon),
                lower = eye.lowerLid.map(::canon),
                iris = canon(eye.irisCenter),
                irisRadius = eye.irisRadius / scale / w,
                innerCorner = li
            )
        }

        /** y of a canonical lid polyline at canonical x (clamped at the corners). */
        fun lidY(lid: List<Vec2>, x: Double): Double {
            val pts = lid.sortedBy { it.x }
            if (x <= pts.first().x) return pts.first().y
            if (x >= pts.last().x) return pts.last().y
            for (k in 0 until pts.size - 1) {
                val a = pts[k]; val b = pts[k + 1]
                if (x <= b.x) {
                    val f = if (b.x - a.x > 1e-12) (x - a.x) / (b.x - a.x) else 0.0
                    return a.y + (b.y - a.y) * f
                }
            }
            return pts.last().y
        }

        /**
         * Places a canonical shape on a face: the inner corner at [innerCorner] (lateral face coords),
         * horizontal extent [width], canthal tilt [tiltDeg]. Returns image pixels.
         */
        fun place(
            canonical: Vec2,
            innerCorner: Vec2,
            width: Double,
            tiltDeg: Double,
            frame: FaceFrame,
            side: EyeSide
        ): Vec2 {
            val t = tan(Math.toRadians(tiltDeg))
            val mid = innerCorner + Vec2(width / 2, width * t / 2)
            val lateral = mid + Vec2(canonical.x * width, (canonical.y + canonical.x * t) * width)
            return frame.fromLateral(lateral, side)
        }
    }
}
