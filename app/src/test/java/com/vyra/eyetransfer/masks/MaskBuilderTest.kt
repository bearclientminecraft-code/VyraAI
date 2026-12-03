package com.vyra.eyetransfer.masks

import com.vyra.eyetransfer.analysis.SyntheticFace
import com.vyra.eyetransfer.analysis.SyntheticFace.EyeSpec
import com.vyra.eyetransfer.core.imageprocessing.ExifOrientation
import com.vyra.eyetransfer.core.masks.Geometry
import com.vyra.eyetransfer.core.masks.MaskBuilder
import com.vyra.eyetransfer.core.masks.PupilEstimator
import com.vyra.eyetransfer.domain.analysis.FaceFeatureExtractor
import com.vyra.eyetransfer.domain.analysis.FaceLandmarkIndices
import com.vyra.eyetransfer.domain.analysis.PointF2
import com.vyra.eyetransfer.domain.masks.Circle
import com.vyra.eyetransfer.domain.masks.MaskBuildResult
import com.vyra.eyetransfer.domain.masks.MaskFailure
import com.vyra.eyetransfer.domain.masks.MaskWarning
import com.vyra.eyetransfer.domain.masks.Pt
import com.vyra.eyetransfer.domain.masks.PupilSource
import com.vyra.eyetransfer.domain.masks.RegionId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MaskBuilderTest {
    private val w = MaskFixtures.W
    private val h = MaskFixtures.H

    @Test fun eyesComeFromTheDetectionInPixelsOfTheOrientedPhoto() {
        val m = MaskFixtures.masks()
        // The subject's right eye is on the left half of the photo, the left eye on the right half.
        val rc = Geometry.centroid(Geometry.sampleClosed(m.rightEye.opening.points))
        val lc = Geometry.centroid(Geometry.sampleClosed(m.leftEye.opening.points))
        assertEquals(0.35f * w, rc.x, 2f); assertEquals(0.40f * h, rc.y, 2f)
        assertEquals(0.65f * w, lc.x, 2f)
        assertEquals(55f, m.leftEye.iris.radius, 0.5f)
        assertEquals(2, m.leftEye.opening.points.count { it.sharp })
        assertEquals(2, m.rightEye.opening.points.count { it.sharp })
        assertEquals(16, m.leftEye.opening.points.size)
    }

    @Test fun pupilIsAssumedWithoutPixelsAndSaysSo() {
        val m = MaskFixtures.masks()
        assertEquals(PupilSource.ASSUMED_RATIO, m.leftEye.pupilSource)
        assertEquals(m.leftEye.iris.radius * MaskBuilder.PUPIL_FALLBACK_RATIO, m.leftEye.pupil.radius, 1e-3f)
        assertTrue(MaskWarning.PUPIL_NOT_MEASURED in m.warnings)
    }

    @Test fun pupilIsMeasuredFromPixelsWhenTheyAllowIt() {
        val f = MaskFixtures.features()
        val l = MaskFixtures.masks(f).leftEye.iris.center
        val r = MaskFixtures.masks(f).rightEye.iris.center
        val sampler = com.vyra.eyetransfer.core.masks.LumaSampler { x, y ->
            val a = MaskFixtures.eyeSampler(l.x, l.y, 55f, 20f).luma(x, y)!!
            val b = MaskFixtures.eyeSampler(r.x, r.y, 55f, 20f).luma(x, y)!!
            // each eye picture is bright outside its own iris, so the darker of the two is the right one
            minOf(a, b)
        }
        val m = MaskFixtures.masks(f, sampler)
        assertEquals(PupilSource.MEASURED, m.leftEye.pupilSource)
        assertEquals(20f, m.leftEye.pupil.radius, 3f)
        assertTrue(MaskWarning.PUPIL_NOT_MEASURED !in m.warnings)
    }

    @Test fun pupilEstimatorRefusesWhatThePixelsDoNotSupport() {
        val iris = Circle(Pt(100f, 100f), 30f)
        assertNull(PupilEstimator.estimate(iris) { x, _ -> 100f + (x.toInt() % 2) }) // no contrast
        assertNull(PupilEstimator.estimate(iris) { _, _ -> null })                    // outside the photo
        assertNull(PupilEstimator.estimate(Circle(Pt(100f, 100f), 3f)) { _, _ -> 100f }) // iris too small
        val p = PupilEstimator.estimate(iris, MaskFixtures.eyeSampler(100f, 100f, 30f, 12f))
        assertNotNull(p)
        assertEquals(12f, p!!.radius, 2f) // the corneal highlight must not shrink the pupil
    }

    @Test fun browsAreSeparateOutlinesOnTheirOwnSide() {
        val m = MaskFixtures.masks()
        val lb = Geometry.centroid(Geometry.sampleClosed(m.leftBrow.shape.points))
        val rb = Geometry.centroid(Geometry.sampleClosed(m.rightBrow.shape.points))
        assertTrue(lb.x > w / 2f && rb.x < w / 2f)
        for (b in listOf(m.leftBrow, m.rightBrow)) {
            val poly = Geometry.sampleClosed(b.shape.points)
            assertTrue(Geometry.isSimple(poly)); assertTrue(Geometry.area(poly) > 100f)
            assertEquals(2, b.shape.points.count { it.sharp })
        }
        // above the eyes
        assertTrue(lb.y < 0.40f * h && rb.y < 0.40f * h)
    }

    @Test fun noseBridgeSitsBetweenTheEyesBelowTheBrows() {
        val m = MaskFixtures.masks()
        val poly = Geometry.sampleClosed(m.noseBridge.shape.points)
        val c = Geometry.centroid(poly)
        val b = Geometry.bounds(poly)
        val rightInner = m.rightEye.opening.points.filter { it.sharp }.maxOf { it.p.x }
        val leftInner = m.leftEye.opening.points.filter { it.sharp }.minOf { it.p.x }
        assertEquals((rightInner + leftInner) / 2f, c.x, 10f)
        // the smooth spline may overshoot its control points by a few percent of the eye distance
        assertTrue(b.left >= rightInner - 25f && b.right <= leftInner + 25f)
        assertTrue(Geometry.isSimple(poly))
        assertTrue(c.y > Geometry.centroid(Geometry.sampleClosed(m.leftBrow.shape.points)).y)
    }

    @Test fun rotatedAndMirroredPhotosStillGiveValidMasks() {
        val base = MaskFixtures.landmarks()
        val rotated = base.map { PointF2(1f - it.x, 1f - it.y) }
        val mirrored = base.map { PointF2(1f - it.x, it.y) }
        for (lm in listOf(rotated, mirrored)) {
            val m = MaskFixtures.masks(MaskFixtures.features(lm))
            for (id in RegionId.entries) {
                val poly = Geometry.sampleClosed(m.outline(id).points)
                assertTrue("$id simple", Geometry.isSimple(poly))
                assertTrue("$id area", Geometry.area(poly) > 100f)
            }
            val bridge = Geometry.bounds(Geometry.sampleClosed(m.noseBridge.shape.points))
            assertTrue(bridge.left > 0.30f * w && bridge.right < 0.70f * w)
        }
    }

    @Test fun portraitPhotoUsesTheOrientedSize() {
        // EXIF 6: the file is stored 3000x2000, the photo is shown 2000x3000. Masks live in the shown size.
        val (ow, oh) = ExifOrientation.orientedSize(3000, 2000, 6)
        assertEquals(2000 to 3000, ow to oh)
        val f = MaskFixtures.features(MaskFixtures.landmarks(ow, oh), ow, oh)
        val m = (MaskBuilder.build(f) as MaskBuildResult.Success).masks
        assertEquals(ow, m.imageWidth); assertEquals(oh, m.imageHeight)
        val b = Geometry.bounds(Geometry.sampleClosed(m.leftEye.opening.points))
        assertTrue(b.right <= ow && b.bottom <= oh)
        assertEquals(0.40f * oh, Geometry.centroid(Geometry.sampleClosed(m.leftEye.opening.points)).y, 2f)
    }

    @Test fun collapsedEyeIsReportedInsteadOfProducingAMask() {
        val lm = MaskFixtures.landmarks(left = EyeSpec(0.65f, 0.40f, 150f, 0f, 55f))
        val f = MaskFixtures.features(lm)
        val r = MaskBuilder.build(f) as MaskBuildResult.Failure
        assertEquals(MaskFailure.DEGENERATE_EYE, r.reason); assertEquals(RegionId.LEFT_EYE, r.region)
    }

    @Test fun collapsedBrowIsReported() {
        val lm = MaskFixtures.landmarks().toMutableList()
        val same = lm[FaceLandmarkIndices.LEFT_BROW.upper[0]]
        (FaceLandmarkIndices.LEFT_BROW.upper + FaceLandmarkIndices.LEFT_BROW.lower).forEach { lm[it] = same }
        val f = MaskFixtures.features(lm)
        val r = MaskBuilder.build(f) as MaskBuildResult.Failure
        assertEquals(MaskFailure.DEGENERATE_BROW, r.reason); assertEquals(RegionId.LEFT_BROW, r.region)
    }

    @Test fun closedEyeWarningIsCarriedOver() {
        val lm = MaskFixtures.landmarks(left = EyeSpec(0.65f, 0.40f, 150f, 8f, 55f)) // opening 8*2/300 < 0.12
        val f = MaskFixtures.features(lm)
        val r = MaskBuilder.build(f)
        if (r is MaskBuildResult.Success) assertTrue(MaskWarning.EYE_PARTLY_CLOSED in r.masks.warnings)
        else assertEquals(MaskFailure.DEGENERATE_EYE, (r as MaskBuildResult.Failure).reason)
    }

    @Test fun extractorStillRejectsFacesCutByTheFrameSoNoMaskIsBuiltFromThem() {
        val lm = MaskFixtures.landmarks(right = EyeSpec(0.03f, 0.40f, 150f, 45f, 55f))
        val r = FaceFeatureExtractor.extract(listOf(lm), w, h)
        assertTrue(r is com.vyra.eyetransfer.domain.analysis.AnalysisResult.Failure)
    }
}
