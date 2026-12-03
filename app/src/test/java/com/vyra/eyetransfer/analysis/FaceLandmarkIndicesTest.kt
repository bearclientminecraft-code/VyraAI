package com.vyra.eyetransfer.analysis

import com.vyra.eyetransfer.domain.analysis.FaceLandmarkIndices as I
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The expected sets are the connection tables of MediaPipe's FaceLandmarksConnections (Python package 0.10.32). */
class FaceLandmarkIndicesTest {
    private fun nodes(vararg pairs: Pair<Int, Int>) = pairs.flatMap { listOf(it.first, it.second) }.toSet()

    private val leftEye = nodes(249 to 390, 263 to 249, 263 to 466, 373 to 374, 374 to 380, 380 to 381, 381 to 382, 382 to 362,
        384 to 398, 385 to 384, 386 to 385, 387 to 386, 388 to 387, 390 to 373, 398 to 362, 466 to 388)
    private val rightEye = nodes(7 to 163, 33 to 7, 33 to 246, 144 to 145, 145 to 153, 153 to 154, 154 to 155, 155 to 133,
        157 to 173, 158 to 157, 159 to 158, 160 to 159, 161 to 160, 163 to 144, 173 to 133, 246 to 161)
    private val leftIris = nodes(474 to 475, 475 to 476, 476 to 477, 477 to 474)
    private val rightIris = nodes(469 to 470, 470 to 471, 471 to 472, 472 to 469)
    private val leftBrow = nodes(276 to 283, 282 to 295, 283 to 282, 293 to 334, 295 to 285, 296 to 336, 300 to 293, 334 to 296)
    private val rightBrow = nodes(46 to 53, 52 to 65, 53 to 52, 63 to 105, 65 to 55, 66 to 107, 70 to 63, 105 to 66)

    @Test fun eyeLidsCoverExactlyTheOfficialEyeLandmarks() {
        assertEquals(leftEye, (I.LEFT_EYE.upperLid + I.LEFT_EYE.lowerLid).toSet())
        assertEquals(rightEye, (I.RIGHT_EYE.upperLid + I.RIGHT_EYE.lowerLid).toSet())
    }

    @Test fun irisRingsMatchTheOfficialIrisLandmarks() {
        assertEquals(leftIris, I.LEFT_EYE.irisRing.toSet())
        assertEquals(rightIris, I.RIGHT_EYE.irisRing.toSet())
    }

    @Test fun irisCentresAreTheFirstPointOfEachIrisBlock() {
        assertEquals(468, I.RIGHT_EYE.irisCenter)
        assertEquals(473, I.LEFT_EYE.irisCenter)
    }

    @Test fun browsCoverExactlyTheOfficialEyebrowLandmarks() {
        assertEquals(leftBrow, (I.LEFT_BROW.upper + I.LEFT_BROW.lower).toSet())
        assertEquals(rightBrow, (I.RIGHT_BROW.upper + I.RIGHT_BROW.lower).toSet())
    }

    @Test fun lidsRunFromOuterToInnerCorner() {
        for (e in listOf(I.LEFT_EYE, I.RIGHT_EYE)) {
            assertEquals(e.outerCorner, e.upperLid.first()); assertEquals(e.outerCorner, e.lowerLid.first())
            assertEquals(e.innerCorner, e.upperLid.last()); assertEquals(e.innerCorner, e.lowerLid.last())
            assertEquals(9, e.upperLid.size); assertEquals(9, e.lowerLid.size)
        }
    }

    @Test fun allIndicesAreInsideTheMesh() {
        val all = listOf(I.LEFT_EYE, I.RIGHT_EYE).flatMap { it.upperLid + it.lowerLid + it.irisRing + it.irisCenter } +
            listOf(I.LEFT_BROW, I.RIGHT_BROW).flatMap { it.upper + it.lower }
        assertTrue(all.all { it in 0 until I.LANDMARK_COUNT })
    }
}
