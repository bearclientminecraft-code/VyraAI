package com.vyra.eyetransfer.core.imageprocessing

object SampleSize {
    /** Power-of-two inSampleSize so the longest side ends up <= [maxDimension] (when possible). */
    fun calculate(width: Int, height: Int, maxDimension: Int): Int {
        require(maxDimension > 0) { "maxDimension must be positive" }
        var sample = 1
        val longest = maxOf(width, height)
        while (longest / sample > maxDimension) sample *= 2
        return sample
    }
}
