package com.vyra.eyetransfer.eyeshape

import com.vyra.eyetransfer.domain.analysis.EyeSide
import com.vyra.eyetransfer.domain.analysis.HeadPose
import com.vyra.eyetransfer.domain.eyeanalysis.EyeAnalyzer
import com.vyra.eyetransfer.domain.eyeanalysis.FaceFrame
import com.vyra.eyetransfer.domain.eyeanalysis.GazeLabel
import com.vyra.eyetransfer.domain.transfer.Vec2
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CanthalTiltTest {
    @Test fun positiveWhenOuterCornerIsHigher() {
        val a = EyeAnalyzer.analyze(TiltFaces.face(6.0), null)!!
        assertEquals(6.0, a.left.canthalTiltDeg, 1e-6)
        assertEquals(6.0, a.right.canthalTiltDeg, 1e-6)
        assertEquals(6.0, a.canthalTiltDeg, 1e-6)
    }

    @Test fun negativeWhenOuterCornerIsLower() {
        val a = EyeAnalyzer.analyze(TiltFaces.face(-4.0), null)!!
        assertEquals(-4.0, a.left.canthalTiltDeg, 1e-6)
        assertEquals(-4.0, a.right.canthalTiltDeg, 1e-6)
    }

    @Test fun headRollDoesNotChangeTheMeasurement() {
        for (roll in listOf(-30.0, -12.0, 0.0, 17.0, 35.0)) {
            val a = EyeAnalyzer.analyze(TiltFaces.face(5.0, rollDeg = roll), null)!!
            assertEquals("roll $roll", 5.0, a.left.canthalTiltDeg, 1e-6)
            assertEquals("roll $roll", 5.0, a.right.canthalTiltDeg, 1e-6)
            assertEquals(roll, a.faceRollDeg, 1e-6)
            // ... while the eye axis against the photo does include the roll (image y points down)
            assertEquals(5.0 - roll, a.left.eyeAxisInPhotoDeg, 1e-6)
            assertEquals(5.0 + roll, a.right.eyeAxisInPhotoDeg, 1e-6)
        }
    }

    @Test fun yawCorrectionStretchesHorizontalDistancesBack() {
        val g = TiltFaces.face(0.0)
        val straight = EyeAnalyzer.analyze(g, HeadPose(0.0, 0.0, 0.0))!!
        val turned = EyeAnalyzer.analyze(g, HeadPose(30.0, 0.0, 0.0))!!
        assertEquals(straight.left.widthPx / Math.cos(Math.toRadians(30.0)), turned.left.widthPx, 1e-6)
    }

    @Test fun faceFrameRoundTripAndUpPointsToBrows() {
        val g = TiltFaces.face(3.0, rollDeg = 20.0)
        val f = FaceFrame.of(g, HeadPose(15.0, -10.0, 20.0))!!
        val p = Vec2(321.0, 456.0)
        val q = f.toImage(f.toFace(p))
        assertEquals(p.x, q.x, 1e-9); assertEquals(p.y, q.y, 1e-9)
        val brow = g.leftEye.browPoints.first()
        assertTrue(f.toFace(brow).y > f.toFace(g.leftEye.irisCenter).y)
        assertTrue(f.toLateral(g.leftEye.outerCorner, EyeSide.LEFT).x > f.toLateral(g.leftEye.innerCorner, EyeSide.LEFT).x)
        assertTrue(f.toLateral(g.rightEye.outerCorner, EyeSide.RIGHT).x > f.toLateral(g.rightEye.innerCorner, EyeSide.RIGHT).x)
    }

    @Test fun measuresSizeIrisPositionGazeAndSymmetry() {
        val a = EyeAnalyzer.analyze(TiltFaces.face(0.0, openness = 0.3), null)!!
        assertEquals(100.0, a.left.widthPx, 1e-6)
        assertEquals(30.0, a.left.heightPx, 1e-6)
        assertEquals(0.3, a.left.aspectRatio, 1e-6)
        assertEquals(220.0, a.interocularPx, 1e-6)
        assertEquals(0.0, a.left.irisPosition.x, 1e-6)
        assertEquals(GazeLabel.CENTER, a.gazeLabel)
        assertEquals(100.0, a.symmetryPercent, 1e-6)
        // iris diameter 2 * 0.22 * 100 px = 11.7 mm
        assertEquals(100.0 * 11.7 / 44.0, a.left.widthMm, 1e-6)
        val looking = EyeAnalyzer.analyze(TiltFaces.face(0.0, irisOffset = 0.2), null)!!
        assertEquals(GazeLabel.SUBJECT_LEFT, looking.gazeLabel)
        assertTrue(looking.left.irisPosition.x > 0.3 && looking.right.irisPosition.x < -0.3)
    }
}
