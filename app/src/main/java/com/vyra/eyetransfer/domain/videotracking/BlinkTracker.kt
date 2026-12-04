package com.vyra.eyetransfer.domain.videotracking

enum class LidState { OPEN, PARTIALLY_CLOSED, CLOSING, CLOSED, OPENING }

data class BlinkSample(
    /** Lid gap relative to this person's own open-eye gap (1 = normally open, 0 = closed). */
    val openness: Double,
    val state: LidState,
    /** Openness change per second (negative while closing). */
    val velocityPerSec: Double
)

/**
 * Eyelid state of one eye from the Target video itself. The lid gap is divided by the face height
 * (does not change with head yaw) and by the person's open-eye gap, which is learned continuously as
 * a high percentile of the last seconds (blinks are short, so they do not lower it).
 * Velocities use real timestamps, so variable frame rates are handled.
 */
class BlinkTracker(private val windowUs: Long = 3_000_000L) {
    private val times = ArrayDeque<Long>()
    private val gaps = ArrayDeque<Double>()
    private var lastOpenness = Double.NaN
    private var lastUs = Long.MIN_VALUE
    private var velocity = 0.0
    private var closedSince = Long.MIN_VALUE
    private var dippedAt = Long.MIN_VALUE
    var blinks = 0
        private set
    var longClosures = 0
        private set

    /** Open-eye gap currently used (null until enough samples). */
    var openGap: Double? = null
        private set

    fun update(gapOverFace: Double, timeUs: Long): BlinkSample {
        times.addLast(timeUs); gaps.addLast(gapOverFace)
        while (times.isNotEmpty() && timeUs - times.first() > windowUs) { times.removeFirst(); gaps.removeFirst() }
        val sorted = gaps.sorted()
        val p = sorted[((sorted.size - 1) * OPEN_PERCENTILE).toInt()]
        // Never let the open level collapse while the eye stays closed for a long time.
        openGap = openGap?.let { if (p >= it * 0.8) p else it } ?: p
        val open = openGap!!.coerceAtLeast(1e-6)
        val o = (gapOverFace / open).coerceIn(0.0, MAX_OPENNESS)
        if (lastUs != Long.MIN_VALUE && timeUs > lastUs) {
            val dt = (timeUs - lastUs) / 1e6
            val v = (o - lastOpenness) / dt
            velocity += OneEuroFilter.alpha(VELOCITY_CUTOFF_HZ, dt) * (v - velocity)
        }
        lastOpenness = o; lastUs = timeUs

        // Blink = dip below BLINK_DIP, then back above REOPENED within MAX_BLINK_US.
        if (o < BLINK_DIP && dippedAt == Long.MIN_VALUE) dippedAt = timeUs
        if (o < CLOSED) { if (closedSince == Long.MIN_VALUE) closedSince = timeUs } else closedSince = Long.MIN_VALUE
        if (o > REOPENED && dippedAt != Long.MIN_VALUE) {
            if (timeUs - dippedAt <= MAX_BLINK_US) blinks++ else longClosures++
            dippedAt = Long.MIN_VALUE
        }
        val state = when {
            o < CLOSED -> LidState.CLOSED
            velocity < -MOVING_PER_SEC -> LidState.CLOSING
            velocity > MOVING_PER_SEC -> LidState.OPENING
            o < PARTIAL -> LidState.PARTIALLY_CLOSED
            else -> LidState.OPEN
        }
        return BlinkSample(o, state, velocity)
    }

    companion object {
        const val OPEN_PERCENTILE = 0.85
        const val MAX_OPENNESS = 1.3
        const val CLOSED = 0.2
        const val PARTIAL = 0.7
        const val BLINK_DIP = 0.35
        const val REOPENED = 0.7
        const val MOVING_PER_SEC = 1.5
        const val VELOCITY_CUTOFF_HZ = 8.0
        const val MAX_BLINK_US = 1_000_000L
    }
}
