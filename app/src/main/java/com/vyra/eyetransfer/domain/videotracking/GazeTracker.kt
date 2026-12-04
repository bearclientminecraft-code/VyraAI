package com.vyra.eyetransfer.domain.videotracking

import com.vyra.eyetransfer.domain.analysis.EyeLandmarks
import com.vyra.eyetransfer.domain.transfer.EyeFrame
import com.vyra.eyetransfer.domain.transfer.Vec2

data class GazeSample(
    /** Iris centre in the eye's own frame (units of eye width; x along outer->inner, y down). */
    val local: Vec2?,
    /** Current iris position minus this person's usual (median) position: the eye movement. */
    val deviation: Vec2,
    /** False while the eye is too closed for the iris to be measured. */
    val measured: Boolean
)

/**
 * Iris movement of one eye in the Target video. The usual position is the median of recent open-eye
 * samples, so the deviation is the real saccade/look-away movement, independent of the eye shape.
 * While the lids are nearly closed the iris landmarks are not reliable and the last deviation is
 * faded out instead of being trusted.
 */
class GazeTracker(private val windowUs: Long = 4_000_000L) {
    private val times = ArrayDeque<Long>()
    private val xs = ArrayDeque<Double>()
    private val ys = ArrayDeque<Double>()
    private var lastDeviation = Vec2(0.0, 0.0)

    fun update(eye: EyeLandmarks, w: Int, h: Int, openness: Double, timeUs: Long): GazeSample {
        fun px(p: com.vyra.eyetransfer.domain.analysis.PointF2) = Vec2(p.x.toDouble() * w, p.y.toDouble() * h)
        val frame = EyeFrame.of(px(eye.outerCorner), px(eye.innerCorner), px(eye.upperLid[4]), px(eye.lowerLid[4]))
            ?: return GazeSample(null, lastDeviation * 0.5, false)
        val local = frame.toLocal(px(eye.irisCenter))
        return sample(local, openness, timeUs)
    }

    /** Pure core (also used by tests). */
    fun sample(local: Vec2, openness: Double, timeUs: Long): GazeSample {
        if (openness < MIN_OPENNESS) {
            lastDeviation = lastDeviation * 0.7
            return GazeSample(local, lastDeviation, false)
        }
        times.addLast(timeUs); xs.addLast(local.x); ys.addLast(local.y)
        while (times.isNotEmpty() && timeUs - times.first() > windowUs) { times.removeFirst(); xs.removeFirst(); ys.removeFirst() }
        val base = Vec2(median(xs), median(ys))
        lastDeviation = local - base
        return GazeSample(local, lastDeviation, true)
    }

    private fun median(v: Collection<Double>): Double = v.sorted().let { it[it.size / 2] }

    companion object { const val MIN_OPENNESS = 0.45 }
}
