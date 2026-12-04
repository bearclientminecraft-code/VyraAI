package com.vyra.eyetransfer.domain.videotracking

import com.vyra.eyetransfer.domain.analysis.EyeSide
import com.vyra.eyetransfer.domain.analysis.PointF2
import kotlin.math.abs
import kotlin.math.hypot

/**
 * How visible each eye is at a given head rotation. Three separate facts are kept apart:
 * - the yaw the pose estimator reports (it saturates at 90 degrees: atan2 of depth vs width);
 * - whether the eye can be seen: the far eye disappears behind the nose bridge (measured from the
 *   landmarks: nose tip beyond the far eye's inner corner) and the near eye turns away beyond ~90;
 * - whether a transfer makes sense: a strongly foreshortened or tiny eye gets less or no transfer.
 * Nothing is invented for hidden eyes: visibility 0 means the original pixels are kept.
 */
object HeadRotation {
    const val FAR_EYE_FADE_START = 40.0
    const val FAR_EYE_FADE_END = 65.0
    const val NEAR_EYE_FADE_START = 75.0
    const val NEAR_EYE_FADE_END = 100.0
    const val NOSE_TIP = 1

    /** yaw > 0 = the subject's left cheek is farther, so the LEFT eye is the far one. */
    fun isFarEye(side: EyeSide, yawDeg: Double): Boolean =
        if (yawDeg >= 0) side == EyeSide.LEFT else side == EyeSide.RIGHT

    fun eyeVisibility(side: EyeSide, yawDeg: Double, foreshortening: Double, eyeWidthPx: Double, pts: List<PointF2>?, w: Int, h: Int): Double {
        val a = abs(yawDeg)
        val far = isFarEye(side, yawDeg)
        var v = if (far) 1.0 - smoothstep(FAR_EYE_FADE_START, FAR_EYE_FADE_END, a)
        else 1.0 - smoothstep(NEAR_EYE_FADE_START, NEAR_EYE_FADE_END, a)
        if (far && pts != null && pts.size > 362) v *= 1.0 - noseCover(side, pts, w, h, eyeWidthPx)
        v *= smoothstep(MIN_EYE_PX, GOOD_EYE_PX, eyeWidthPx)
        v *= smoothstep(MIN_FORESHORTENING, GOOD_FORESHORTENING, foreshortening)
        return v.coerceIn(0.0, 1.0)
    }

    /** 0..1: how far the nose tip reaches over the far eye's inner corner (along the eye line). */
    fun noseCover(side: EyeSide, pts: List<PointF2>, w: Int, h: Int, eyeWidthPx: Double): Double {
        fun px(i: Int) = doubleArrayOf(pts[i].x.toDouble() * w, pts[i].y.toDouble() * h)
        val ro = px(33); val lo = px(263)
        val ax = lo[0] - ro[0]; val ay = lo[1] - ro[1]
        val len = hypot(ax, ay)
        if (len < 1e-6) return 1.0
        val ux = ax / len; val uy = ay / len
        fun proj(p: DoubleArray) = (p[0] - ro[0]) * ux + (p[1] - ro[1]) * uy
        val nose = proj(px(NOSE_TIP))
        val overlap = if (side == EyeSide.LEFT) nose - proj(px(362)) else proj(px(133)) - nose
        return smoothstep(0.0, 0.35 * eyeWidthPx.coerceAtLeast(1.0), overlap)
    }

    fun smoothstep(e0: Double, e1: Double, x: Double): Double {
        val t = ((x - e0) / (e1 - e0)).coerceIn(0.0, 1.0)
        return t * t * (3 - 2 * t)
    }

    const val MIN_EYE_PX = 5.0
    const val GOOD_EYE_PX = 12.0
    const val MIN_FORESHORTENING = 0.10
    const val GOOD_FORESHORTENING = 0.22
}

object TrackingConfidence {
    /** Confidence of a fresh measurement from landmark self-consistency (MediaPipe gives no score). */
    fun measured(f: com.vyra.eyetransfer.domain.analysis.FaceFeatures, w: Int, h: Int, faces: Int, justReacquired: Boolean): Double {
        var c = 1.0
        for (e in listOf(f.leftEye, f.rightEye)) {
            val xs = e.outline.map { it.x }; val ys = e.outline.map { it.y }
            val i = e.irisCenter
            val pad = (xs.max() - xs.min()) * 0.25f
            if (i.x < xs.min() - pad || i.x > xs.max() + pad || i.y < ys.min() - pad * 2 || i.y > ys.max() + pad * 2) c *= 0.6
        }
        val iod = hypot(((f.leftEye.irisCenter.x - f.rightEye.irisCenter.x) * w).toDouble(), ((f.leftEye.irisCenter.y - f.rightEye.irisCenter.y) * h).toDouble())
        if (iod < 30) c *= 0.5
        if (justReacquired) c *= 0.8
        return c.coerceIn(0.0, 1.0)
    }

    /** Confidence of a held (not re-measured) state: falls to 0 at the end of the hold time. */
    fun held(last: Double, ageUs: Long, holdUs: Long): Double =
        (last * 0.8 * (1.0 - ageUs.toDouble() / holdUs.coerceAtLeast(1))).coerceIn(0.0, 1.0)
}

/**
 * Transfer weight of one eye over time: follows its target (visibility x confidence x occlusion)
 * but with limited speed, so a lost/found face or an eye turning away fades instead of popping.
 */
class WeightRamp(private val upPerSec: Double = 3.0, private val downPerSec: Double = 8.0) {
    private var value = 0.0
    private var lastUs = Long.MIN_VALUE
    fun update(target: Double, timeUs: Long): Double {
        val t = target.coerceIn(0.0, 1.0)
        if (lastUs == Long.MIN_VALUE || timeUs <= lastUs) { lastUs = timeUs; if (value == 0.0 && lastUs == timeUs) value = 0.0; return value.also { if (t < it) value = t } }
        val dt = (timeUs - lastUs) / 1e6
        lastUs = timeUs
        value = if (t > value) minOf(t, value + upPerSec * dt) else maxOf(t, value - downPerSec * dt)
        return value
    }
    val current: Double get() = value
}
