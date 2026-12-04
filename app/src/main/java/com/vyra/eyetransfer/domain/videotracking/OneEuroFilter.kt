package com.vyra.eyetransfer.domain.videotracking

import kotlin.math.PI
import kotlin.math.abs

/**
 * One Euro filter (Casiez et al. 2012) on irregular timestamps: little smoothing when the signal
 * moves fast (no lag on blinks and saccades), strong smoothing when it is nearly still (no jitter).
 * [velocityScale] divides the derivative before it changes the cutoff, so the same parameters work
 * for faces of any size (pass the face height in pixels).
 */
class OneEuroFilter(
    private val minCutoffHz: Double,
    private val beta: Double,
    private val derivativeCutoffHz: Double = 1.0
) {
    private var x: Double = 0.0
    private var dx: Double = 0.0
    private var lastUs: Long = Long.MIN_VALUE
    val initialized: Boolean get() = lastUs != Long.MIN_VALUE

    fun reset() { lastUs = Long.MIN_VALUE; dx = 0.0 }

    fun filter(value: Double, timeUs: Long, velocityScale: Double = 1.0): Double {
        if (!initialized || timeUs <= lastUs) {
            if (!initialized) { x = value; dx = 0.0 }
            lastUs = if (initialized) lastUs else timeUs
            if (timeUs > lastUs) lastUs = timeUs
            return if (timeUs <= lastUs && initialized) x else value
        }
        val dt = (timeUs - lastUs) / 1e6
        lastUs = timeUs
        val rawDx = (value - x) / dt
        dx += alpha(derivativeCutoffHz, dt) * (rawDx - dx)
        val speed = abs(dx) / velocityScale.coerceAtLeast(1e-9)
        val cutoff = minCutoffHz + beta * speed
        x += alpha(cutoff, dt) * (value - x)
        return x
    }

    val value: Double get() = x

    companion object {
        fun alpha(cutoffHz: Double, dtSec: Double): Double {
            val tau = 1.0 / (2.0 * PI * cutoffHz)
            return 1.0 / (1.0 + tau / dtSec)
        }
    }
}

/** Filter parameters of one landmark group. */
data class FilterTuning(val minCutoffHz: Double, val beta: Double)

/**
 * Temporal filter for a whole landmark set. Eye corners and brows are smoothed strongly (they
 * jitter but barely move relative to the face), eyelids and iris weakly (blinks and saccades are
 * fast and must not lag). [strength] 0..1 comes from the Temporal Smoothing setting: 0 = raw.
 */
class LandmarkTemporalFilter(private val groupOf: (Int) -> FilterTuning, strength: Double = 0.6) {
    private val s = strength.coerceIn(0.0, 1.0)
    private var xs: Array<OneEuroFilter> = emptyArray()
    private var ys: Array<OneEuroFilter> = emptyArray()

    fun reset() { xs = emptyArray(); ys = emptyArray() }

    /** [points] interleaved x,y in pixels; [faceScale] face height in pixels. Returns a new array. */
    fun filter(points: DoubleArray, timeUs: Long, faceScale: Double): DoubleArray {
        if (s <= 0.0) return points.copyOf()
        val n = points.size / 2
        if (xs.size != n) {
            xs = Array(n) { make(it) }
            ys = Array(n) { make(it) }
        }
        val out = DoubleArray(points.size)
        for (i in 0 until n) {
            out[2 * i] = xs[i].filter(points[2 * i], timeUs, faceScale)
            out[2 * i + 1] = ys[i].filter(points[2 * i + 1], timeUs, faceScale)
        }
        return out
    }

    private fun make(i: Int): OneEuroFilter {
        val t = groupOf(i)
        // Weaker smoothing = higher cutoff. strength 1 keeps the tuning, 0.5 doubles the cutoff.
        val k = 1.0 / s.coerceAtLeast(0.05)
        return OneEuroFilter(t.minCutoffHz * k, t.beta)
    }

    companion object {
        val CORNERS = FilterTuning(minCutoffHz = 1.5, beta = 8.0)
        val LIDS = FilterTuning(minCutoffHz = 4.0, beta = 40.0)
        val IRIS = FilterTuning(minCutoffHz = 3.0, beta = 30.0)
        val FACE = FilterTuning(minCutoffHz = 1.2, beta = 6.0)
    }
}
