package com.vyra.eyetransfer.analysis

import com.vyra.eyetransfer.analysis.SyntheticFace.EyeSpec
import com.vyra.eyetransfer.core.geometry.Coordinates
import com.vyra.eyetransfer.core.geometry.OverlayGeometry
import com.vyra.eyetransfer.core.geometry.OverlayRole
import com.vyra.eyetransfer.core.geometry.OverlayShape
import com.vyra.eyetransfer.domain.analysis.AnalysisFailure
import com.vyra.eyetransfer.domain.analysis.AnalysisResult
import com.vyra.eyetransfer.domain.analysis.AnalysisWarning
import com.vyra.eyetransfer.domain.analysis.EyeSide
import com.vyra.eyetransfer.domain.analysis.FaceFeatureExtractor
import com.vyra.eyetransfer.domain.analysis.FaceFeatures
import com.vyra.eyetransfer.domain.analysis.PointF2
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FaceFeatureExtractorTest {
    private val w = 4000
    private val h = 3000

    // Subject's right eye is on the left half of the image, the left eye on the right half.
    private fun face(
        imageW: Int = w, imageH: Int = h,
        rightEye: EyeSpec = EyeSpec(0.40f, 0.45f, 120f, 40f, 45f),
        leftEye: EyeSpec = EyeSpec(0.60f, 0.45f, 120f, 40f, 45f)
    ) = SyntheticFace.build(imageW, imageH, rightEye, leftEye)

    private fun ok(r: AnalysisResult): FaceFeatures = (r as AnalysisResult.Success).features
    private fun fail(r: AnalysisResult): AnalysisFailure = (r as AnalysisResult.Failure).reason

    @Test fun noFaceIsReported() =
        assertEquals(AnalysisFailure.NO_FACE, fail(FaceFeatureExtractor.extract(emptyList(), w, h)))

    @Test fun meshWithoutIrisPointsIsRejected() =
        assertEquals(AnalysisFailure.DETECTION_FAILED, fail(FaceFeatureExtractor.extract(listOf(face().take(468)), w, h)))

    @Test fun nonFiniteLandmarksAreRejected() {
        val f = face().toMutableList().also { it[10] = PointF2(Float.NaN, 0.5f) }
        assertEquals(AnalysisFailure.DETECTION_FAILED, fail(FaceFeatureExtractor.extract(listOf(f), w, h)))
    }

    @Test fun invalidImageSizeIsRejected() =
        assertEquals(AnalysisFailure.IMAGE_UNREADABLE, fail(FaceFeatureExtractor.extract(listOf(face()), 0, h)))

    @Test fun leftEyeIsOnTheRightHalfAndRightEyeOnTheLeftHalf() {
        val f = ok(FaceFeatureExtractor.extract(listOf(face()), w, h))
        assertEquals(EyeSide.LEFT, f.leftEye.side)
        assertEquals(EyeSide.RIGHT, f.rightEye.side)
        assertTrue(f.leftEye.irisCenter.x > 0.5f)
        assertTrue(f.rightEye.irisCenter.x < 0.5f)
        assertEquals(0.60f, f.leftEye.irisCenter.x, 1e-5f)
        assertEquals(0.40f, f.rightEye.irisCenter.x, 1e-5f)
    }

    @Test fun cornersAndLidsAreInTheRightPlace() {
        val f = ok(FaceFeatureExtractor.extract(listOf(face()), w, h))
        // right eye: outer corner on the far left, inner corner towards the nose
        assertEquals(0.40f - 120f / w, f.rightEye.outerCorner.x, 1e-5f)
        assertEquals(0.40f + 120f / w, f.rightEye.innerCorner.x, 1e-5f)
        // left eye mirrored
        assertEquals(0.60f + 120f / w, f.leftEye.outerCorner.x, 1e-5f)
        assertEquals(0.60f - 120f / w, f.leftEye.innerCorner.x, 1e-5f)
        // upper lid above, lower lid below the iris centre
        assertTrue(f.leftEye.upperLid[4].y < f.leftEye.irisCenter.y)
        assertTrue(f.leftEye.lowerLid[4].y > f.leftEye.irisCenter.y)
        assertEquals(9, f.leftEye.upperLid.size)
        assertEquals(16, f.leftEye.outline.size)
        assertEquals(10, f.leftEyebrow.outline.size)
    }

    @Test fun irisRadiusIsMeasuredInPixelsEvenOnANonSquareImage() {
        val f = ok(FaceFeatureExtractor.extract(listOf(face()), w, h))
        assertEquals(45f, f.leftEye.irisRadiusPx(w, h), 0.01f)
        // The same normalized points describe a proportionally smaller iris in a smaller bitmap of the photo.
        assertEquals(45f / 4f, f.leftEye.irisRadiusPx(w / 4, h / 4), 0.01f)
    }

    @Test fun pupilCentreIsTheIrisCentre() {
        val f = ok(FaceFeatureExtractor.extract(listOf(face()), w, h))
        assertEquals(f.leftEye.irisCenter, f.leftEye.pupilCenter)
    }

    @Test fun largestFaceWinsAndMultipleFacesAreFlagged() {
        val small = SyntheticFace.build(w, h, EyeSpec(0.2f, 0.2f, 30f, 10f, 11f), EyeSpec(0.3f, 0.2f, 30f, 10f, 11f), PointF2(0.25f, 0.2f))
        val big = face()
        val f = ok(FaceFeatureExtractor.extract(listOf(small, big), w, h))
        assertEquals(2, f.faceCount)
        assertEquals(0.60f, f.leftEye.irisCenter.x, 1e-5f)
        assertTrue(AnalysisWarning.MULTIPLE_FACES in f.warnings)
        assertFalse(AnalysisWarning.MULTIPLE_FACES in ok(FaceFeatureExtractor.extract(listOf(big), w, h)).warnings)
    }

    @Test fun eyesCutOffByTheFrameAreAnError() {
        val cut = face(leftEye = EyeSpec(0.999f, 0.45f, 120f, 40f, 45f))
        assertEquals(AnalysisFailure.EYES_OUT_OF_FRAME, fail(FaceFeatureExtractor.extract(listOf(cut), w, h)))
    }

    @Test fun eyebrowsOutsideTheFrameAreNotFatal() {
        val f = face().toMutableList()
        f[276] = PointF2(1.2f, 0.1f)
        assertTrue(FaceFeatureExtractor.extract(listOf(f), w, h) is AnalysisResult.Success)
    }

    @Test fun closedEyeAndSmallFaceProduceWarnings() {
        val closed = face(leftEye = EyeSpec(0.60f, 0.45f, 120f, 5f, 45f))
        val f = ok(FaceFeatureExtractor.extract(listOf(closed), w, h))
        assertTrue(AnalysisWarning.LEFT_EYE_CLOSED in f.warnings)
        assertFalse(AnalysisWarning.RIGHT_EYE_CLOSED in f.warnings)
        assertFalse(AnalysisWarning.SMALL_FACE in f.warnings)

        // 300x225 photo: the iris centres are 0.2 * 300 = 60 px apart, below the 80 px threshold
        val tinyFace = face(
            imageW = 300, imageH = 225,
            rightEye = EyeSpec(0.40f, 0.45f, 15f, 5f, 6f), leftEye = EyeSpec(0.60f, 0.45f, 15f, 5f, 6f)
        )
        val tiny = ok(FaceFeatureExtractor.extract(listOf(tinyFace), 300, 225))
        assertTrue(AnalysisWarning.SMALL_FACE in tiny.warnings)
    }

    @Test fun portraitPhotoKeepsItsOwnShape() {
        val pw = 3024; val ph = 4032 // already orientation-corrected size of an EXIF-6 phone photo
        val f = ok(FaceFeatureExtractor.extract(listOf(face(pw, ph)), pw, ph))
        assertEquals(pw, f.imageWidth); assertEquals(ph, f.imageHeight)
        assertEquals(45f, f.leftEye.irisRadiusPx(pw, ph), 0.01f)
    }

    // ---- overlay: normalized landmarks -> view pixels

    @Test fun overlayPlacesIrisCircleAndCornersInViewSpace() {
        val f = ok(FaceFeatureExtractor.extract(listOf(face()), w, h))
        val fit = Coordinates.fit(400f, 600f, w, h) // 4000x3000 photo shown in a 400x600 view -> 400x300, y offset 150
        val shapes = OverlayGeometry.shapes(f, fit)

        val circles = shapes.filterIsInstance<OverlayShape.Circle>()
        assertEquals(2, circles.size)
        val left = circles.maxByOrNull { it.center.x }!!
        assertEquals(0.60f * 400f, left.center.x, 1e-3f)
        assertEquals(150f + 0.45f * 300f, left.center.y, 1e-3f)
        assertEquals(45f * (400f / w), left.radius, 1e-3f) // photo pixels -> view pixels

        assertEquals(4, shapes.count { it.role == OverlayRole.EYE_CORNER })
        assertEquals(2, shapes.count { it.role == OverlayRole.EYE_OUTLINE })
        assertEquals(2, shapes.count { it.role == OverlayRole.EYEBROW })
        assertEquals(2, shapes.count { it.role == OverlayRole.IRIS_CENTER })
    }

    @Test fun overlayIsEmptyForAnEmptyView() {
        val f = ok(FaceFeatureExtractor.extract(listOf(face()), w, h))
        assertTrue(OverlayGeometry.shapes(f, Coordinates.fit(0f, 0f, w, h)).isEmpty())
    }
}
