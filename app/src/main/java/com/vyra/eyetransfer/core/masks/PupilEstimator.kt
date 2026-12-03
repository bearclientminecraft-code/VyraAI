package com.vyra.eyetransfer.core.masks

import com.vyra.eyetransfer.domain.masks.Circle
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** Luminance (0..255) at a continuous point of the oriented full-resolution image; null outside the image. */
fun interface LumaSampler {
    fun luma(x: Float, y: Float): Float?
}

/**
 * The landmark model has no pupil output, so the pupil circle is measured from pixels:
 * luminance is sampled along rays from the iris centre, a dark/bright threshold is found (Otsu) and
 * the pupil radius is the MEDIAN over rays of the first ray position that turns bright
 * (the median ignores corneal highlights and eyelid shadows on a few rays).
 *
 * It returns null when the photo does not support a measurement (low contrast, e.g. very dark
 * irises, or an implausible result). The caller then labels the pupil as assumed, never as measured.
 * Acceptance limits are heuristics, not tuned on data.
 */
object PupilEstimator {
    const val RAYS = 24
    const val MIN_CONTRAST = 12f
    const val MIN_RATIO = 0.18f
    const val MAX_RATIO = 0.75f
    private const val MIN_IRIS_RADIUS_PX = 6f

    fun estimate(iris: Circle, sampler: LumaSampler): Circle? {
        val r = iris.radius
        if (!r.isFinite() || r < MIN_IRIS_RADIUS_PX) return null
        val steps = (r).toInt().coerceIn(8, 64)
        val reach = 0.95f

        val profiles = ArrayList<FloatArray>(RAYS)
        val all = ArrayList<Float>(RAYS * steps)
        for (k in 0 until RAYS) {
            val a = 2.0 * PI * k / RAYS
            val dx = cos(a).toFloat()
            val dy = sin(a).toFloat()
            val prof = FloatArray(steps)
            for (s in 0 until steps) {
                val d = reach * r * (s + 0.5f) / steps
                val l = sampler.luma(iris.center.x + dx * d, iris.center.y + dy * d) ?: return null
                prof[s] = l
                all.add(l)
            }
            profiles.add(prof)
        }

        val threshold = otsu(all) ?: return null
        val dark = all.filter { it < threshold }
        val bright = all.filter { it >= threshold }
        if (dark.isEmpty() || bright.isEmpty()) return null
        if (bright.average() - dark.average() < MIN_CONTRAST) return null

        val radii = ArrayList<Float>(RAYS)
        for (prof in profiles) {
            var found = -1
            for (s in 0 until steps - 1) {
                if (prof[s] >= threshold && prof[s + 1] >= threshold) { found = s; break }
            }
            radii.add(if (found < 0) reach * r else reach * r * found / steps)
        }
        radii.sort()
        val median = (radii[radii.size / 2] + radii[(radii.size - 1) / 2]) / 2f
        val ratio = median / r
        if (ratio < MIN_RATIO || ratio > MAX_RATIO) return null
        return Circle(iris.center, median)
    }

    /** Otsu threshold over 256 bins; null if the data is flat. */
    internal fun otsu(values: List<Float>): Float? {
        if (values.isEmpty()) return null
        val hist = IntArray(256)
        for (v in values) hist[v.toInt().coerceIn(0, 255)]++
        val total = values.size.toDouble()
        var sumAll = 0.0
        for (i in 0 until 256) sumAll += i.toDouble() * hist[i]
        var wB = 0.0
        var sumB = 0.0
        var bestVar = -1.0
        var best = -1
        for (t in 0 until 256) {
            wB += hist[t]
            if (wB == 0.0) continue
            val wF = total - wB
            if (wF == 0.0) break
            sumB += t.toDouble() * hist[t]
            val mB = sumB / wB
            val mF = (sumAll - sumB) / wF
            val between = wB * wF * (mB - mF) * (mB - mF)
            if (between > bestVar) { bestVar = between; best = t }
        }
        return if (best < 0 || bestVar <= 0.0) null else best + 1f
    }
}
