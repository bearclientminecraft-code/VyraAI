package com.vyra.eyetransfer.transfer

import com.vyra.eyetransfer.core.imageprocessing.SampleSize
import com.vyra.eyetransfer.domain.analysis.EyeSide
import com.vyra.eyetransfer.domain.transfer.FaceGeometryPx
import com.vyra.eyetransfer.domain.transfer.ReferenceScale
import com.vyra.eyetransfer.domain.transfer.TransferFailure
import com.vyra.eyetransfer.domain.transfer.TransferValidator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TransferValidatorTest {
    private val ref = SyntheticEyes.face(2000, 1500, 1000.0, 700.0, 400.0, 160.0, tiltDeg = 10.0)
    private val tgt = SyntheticEyes.face(1000, 800, 500.0, 350.0, 200.0, 80.0, tiltDeg = -5.0)

    @Test fun acceptsTwoNormalFacesWithDifferentTiltAndSize() = assertNull(TransferValidator.validate(ref, tgt))

    @Test fun rejectsClosedEyes() {
        val closed = SyntheticEyes.face(1000, 800, 500.0, 350.0, 200.0, 80.0, openness = 0.05)
        assertEquals(TransferFailure.TARGET_EYES_CLOSED, TransferValidator.validate(ref, closed))
        assertEquals(TransferFailure.REFERENCE_EYES_CLOSED, TransferValidator.validate(closed, tgt))
    }

    @Test fun rejectsTinyFaces() {
        val tiny = SyntheticEyes.face(1000, 800, 500.0, 350.0, 30.0, 12.0)
        assertEquals(TransferFailure.TARGET_FACE_TOO_SMALL, TransferValidator.validate(ref, tiny))
    }

    @Test fun rejectsStronglyTurnedHead() {
        val turned = FaceGeometryPx(
            1000, 800,
            leftEye = SyntheticEyes.eye(EyeSide.LEFT, 560.0, 350.0, 40.0),
            rightEye = SyntheticEyes.eye(EyeSide.RIGHT, 440.0, 350.0, 90.0)
        )
        assertEquals(TransferFailure.REFERENCE_HEAD_TURNED, TransferValidator.validate(turned, tgt))
    }

    @Test fun rejectsLandmarksWhoseEyeScaleContradictsInterEyeDistance() {
        val odd = SyntheticEyes.face(2000, 1500, 1000.0, 700.0, 1200.0, 60.0)
        assertEquals(TransferFailure.INCONSISTENT_LANDMARKS, TransferValidator.validate(odd, tgt))
    }

    @Test fun referenceSampleSizeKeepsEnoughResolution() {
        assertEquals(4, ReferenceScale.sampleSize(800.0, 100.0))
        assertEquals(1, ReferenceScale.sampleSize(100.0, 100.0))
        assertEquals(1, ReferenceScale.sampleSize(50.0, 100.0))
        assertEquals(1, ReferenceScale.sampleSize(Double.NaN, 100.0))
    }

    @Test fun maxLongSideMakesTheDecoderPickExactlyThatSample() {
        for ((w, h) in listOf(4000 to 3000, 3024 to 4032, 8160 to 6120, 1080 to 1920)) {
            for (s in listOf(1, 2, 4, 8)) {
                assertEquals("w=$w h=$h s=$s", s, SampleSize.calculate(w, h, ReferenceScale.maxLongSideFor(w, h, s)))
            }
        }
    }
}
