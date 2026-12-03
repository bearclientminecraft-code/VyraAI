package com.vyra.eyetransfer.eyeshape

import com.vyra.eyetransfer.domain.analysis.EyeSide
import com.vyra.eyetransfer.domain.transfer.FaceGeometryPx
import com.vyra.eyetransfer.transfer.SyntheticEyes
import kotlin.math.cos
import kotlin.math.sin

/**
 * TEST INPUT ONLY: faces with a known canthal tilt [tiltDeg], head roll [rollDeg] and a common gaze:
 * [irisOffset] moves both irises the same way along the photo's x (both eyes look the same direction).
 */
object TiltFaces {
    fun face(
        tiltDeg: Double, rollDeg: Double = 0.0, eyeWidth: Double = 100.0, iod: Double = 220.0,
        openness: Double = 0.32, irisOffset: Double = 0.0, cx: Double = 500.0, cy: Double = 400.0
    ): FaceGeometryPx {
        val r = Math.toRadians(rollDeg)
        val dx = cos(r) * iod / 2; val dy = sin(r) * iod / 2
        // Right eye of the subject is on the image left; positive tilt raises both outer corners.
        val right = SyntheticEyes.eye(EyeSide.RIGHT, cx - dx, cy - dy, eyeWidth, openness, rollDeg + tiltDeg, irisOffset = irisOffset)
        val left = SyntheticEyes.eye(EyeSide.LEFT, cx + dx, cy + dy, eyeWidth, openness, rollDeg - tiltDeg, irisOffset = irisOffset)
        return FaceGeometryPx(1000, 800, left, right)
    }
}
