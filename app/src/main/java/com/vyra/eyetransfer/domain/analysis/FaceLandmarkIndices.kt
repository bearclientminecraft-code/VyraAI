package com.vyra.eyetransfer.domain.analysis

/**
 * Landmark numbers of the MediaPipe Face Landmarker mesh (478 points: 468 face points + 10 iris
 * points). They follow the official connection tables (FACE_LANDMARKS_LEFT/RIGHT_EYE, _IRIS,
 * _EYEBROW); a unit test compares them with those tables.
 */
object FaceLandmarkIndices {
    const val LANDMARK_COUNT = 478

    class Eye(
        val outerCorner: Int,
        val innerCorner: Int,
        val upperLid: List<Int>,
        val lowerLid: List<Int>,
        val irisCenter: Int,
        val irisRing: List<Int>
    )

    class Brow(val upper: List<Int>, val lower: List<Int>)

    /** The eye on the left half of an unmirrored photo (landmarks around 33 / 133, iris 468–472). */
    val RIGHT_EYE = Eye(
        outerCorner = 33, innerCorner = 133,
        upperLid = listOf(33, 246, 161, 160, 159, 158, 157, 173, 133),
        lowerLid = listOf(33, 7, 163, 144, 145, 153, 154, 155, 133),
        irisCenter = 468, irisRing = listOf(469, 470, 471, 472)
    )

    /** The eye on the right half of an unmirrored photo (landmarks around 263 / 362, iris 473–477). */
    val LEFT_EYE = Eye(
        outerCorner = 263, innerCorner = 362,
        upperLid = listOf(263, 466, 388, 387, 386, 385, 384, 398, 362),
        lowerLid = listOf(263, 249, 390, 373, 374, 380, 381, 382, 362),
        irisCenter = 473, irisRing = listOf(474, 475, 476, 477)
    )

    val RIGHT_BROW = Brow(
        upper = listOf(46, 53, 52, 65, 55),
        lower = listOf(70, 63, 105, 66, 107)
    )

    val LEFT_BROW = Brow(
        upper = listOf(276, 283, 282, 295, 285),
        lower = listOf(300, 293, 334, 296, 336)
    )
}
