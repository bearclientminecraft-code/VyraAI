package com.vyra.eyetransfer.transfer

import com.vyra.eyetransfer.domain.analysis.EyeSide
import com.vyra.eyetransfer.domain.transfer.EyeGeometryPx
import com.vyra.eyetransfer.domain.transfer.FaceGeometryPx
import com.vyra.eyetransfer.domain.transfer.Vec2
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** TEST INPUT ONLY: eyes with exactly known geometry in pixels, optionally tilted. */
object SyntheticEyes {
    fun eye(
        side: EyeSide, cx: Double, cy: Double, width: Double, openness: Double = 0.32,
        tiltDeg: Double = 0.0, irisRatio: Double = 0.22, irisOffset: Double = 0.0, withBrow: Boolean = true
    ): EyeGeometryPx {
        val outerOnLeft = side == EyeSide.RIGHT
        val t = Math.toRadians(tiltDeg)
        val ux = cos(t); val uy = sin(t)
        val vx = -uy; val vy = ux
        fun at(a: Double, b: Double) = Vec2(cx + ux * a + vx * b, cy + uy * a + vy * b)
        val half = width / 2.0
        val lift = openness * width / 2.0
        val n = 8
        val upper = ArrayList<Vec2>(); val lower = ArrayList<Vec2>()
        for (i in 0..n) {
            val s = i.toDouble() / n
            val a = (if (outerOnLeft) -1 else 1) * half * (1 - 2 * s)
            val h = lift * sin(PI * s)
            upper += at(a, -h)
            lower += at(a, h)
        }
        val brow = if (withBrow) (0..4).map { k -> at(-half + k * width / 4.0, -0.9 * width) } +
            (0..4).map { k -> at(-half + k * width / 4.0, -0.75 * width) } else emptyList()
        return EyeGeometryPx(side, upper, lower, at(irisOffset * width, 0.0), irisRatio * width, brow)
    }

    fun face(
        w: Int, h: Int, cx: Double, cy: Double, interocular: Double, eyeWidth: Double,
        tiltDeg: Double = 0.0, openness: Double = 0.32
    ): FaceGeometryPx {
        val t = Math.toRadians(tiltDeg)
        val dx = cos(t) * interocular / 2; val dy = sin(t) * interocular / 2
        return FaceGeometryPx(
            w, h,
            leftEye = eye(EyeSide.LEFT, cx + dx, cy + dy, eyeWidth, openness, tiltDeg),
            rightEye = eye(EyeSide.RIGHT, cx - dx, cy - dy, eyeWidth, openness, tiltDeg)
        )
    }
}
