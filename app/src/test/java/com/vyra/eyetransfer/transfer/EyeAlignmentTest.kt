package com.vyra.eyetransfer.transfer

import com.vyra.eyetransfer.analysis.SyntheticFace
import com.vyra.eyetransfer.domain.analysis.AnalysisResult
import com.vyra.eyetransfer.domain.analysis.EyeSide
import com.vyra.eyetransfer.domain.analysis.FaceFeatureExtractor
import com.vyra.eyetransfer.domain.transfer.EyeBlendMask
import com.vyra.eyetransfer.domain.transfer.EyeGeometryPx
import com.vyra.eyetransfer.domain.transfer.EyeTransferPlanner
import com.vyra.eyetransfer.domain.transfer.FaceAlignment
import com.vyra.eyetransfer.domain.transfer.PlanResult
import com.vyra.eyetransfer.domain.transfer.TransferFailure
import com.vyra.eyetransfer.domain.transfer.Vec2
import com.vyra.eyetransfer.domain.transfer.WarpModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EyeAlignmentTest {
    private fun success(r: PlanResult) = (r as PlanResult.Success).plan

    @Test fun mapsTargetLandmarksOntoReferenceLandmarks() {
        val target = SyntheticEyes.eye(EyeSide.RIGHT, 400.0, 300.0, 80.0, openness = 0.30, tiltDeg = 8.0)
        val reference = SyntheticEyes.eye(EyeSide.RIGHT, 900.0, 650.0, 200.0, openness = 0.36, tiltDeg = -12.0, irisOffset = 0.05)
        val plan = success(EyeTransferPlanner.plan(target, reference, 1000, 800, 2000, 1500))
        assertEquals(WarpModel.THIN_PLATE_SPLINE, plan.model)
        val src = EyeTransferPlanner.controlPoints(target)
        val dst = EyeTransferPlanner.controlPoints(reference)
        for (i in src.indices) {
            val q = plan.field.map(src[i].x, src[i].y)
            assertEquals("x of control point $i", dst[i].x, q.x, 1.5)
            assertEquals("y of control point $i", dst[i].y, q.y, 1.5)
        }
    }

    @Test fun pureSimilarityCaseIsReproducedEverywhere() {
        val target = SyntheticEyes.eye(EyeSide.LEFT, 300.0, 250.0, 60.0, tiltDeg = 0.0)
        val reference = SyntheticEyes.eye(EyeSide.LEFT, 700.0, 500.0, 150.0, tiltDeg = 20.0)
        val plan = success(EyeTransferPlanner.plan(target, reference, 800, 600, 1600, 1200))
        val sim = FaceAlignment.eyeCorners(target, reference)!!
        assertEquals(2.5, sim.scale, 1e-9)
        assertEquals(20.0, Math.toDegrees(sim.rotationRadians), 1e-9)
        for (p in listOf(Vec2(300.0, 250.0), Vec2(285.0, 245.0), Vec2(320.0, 262.0), Vec2(260.0, 230.0))) {
            val e = sim.apply(p); val q = plan.field.map(p.x, p.y)
            assertEquals(e.x, q.x, 0.05); assertEquals(e.y, q.y, 0.05)
        }
        assertTrue(plan.field.minRelativeJacobian(sim.scale * sim.scale) > 0.95)
    }

    @Test fun differentWidthAndHeightAreAdaptedNotCopied() {
        val target = SyntheticEyes.eye(EyeSide.RIGHT, 200.0, 200.0, 100.0, openness = 0.24)
        val reference = SyntheticEyes.eye(EyeSide.RIGHT, 200.0, 200.0, 100.0, openness = 0.40)
        val plan = success(EyeTransferPlanner.plan(target, reference, 400, 400, 400, 400))
        val tTop = target.upperLid[4]; val rTop = reference.upperLid[4]
        assertEquals(rTop.y, plan.field.map(tTop.x, tTop.y).y, 1.0)
        // Inside the region of interest but beyond the eye corner: the lid shape change must not leak here.
        val far = Vec2(290.0, 200.0)
        val qf = plan.field.map(far.x, far.y)
        assertEquals(far.x, qf.x, 1.5); assertEquals(far.y, qf.y, 1.5)
    }

    @Test fun roisCoverMaskAndReferenceRegion() {
        val target = SyntheticEyes.eye(EyeSide.RIGHT, 400.0, 300.0, 80.0)
        val reference = SyntheticEyes.eye(EyeSide.RIGHT, 500.0, 400.0, 160.0)
        val plan = success(EyeTransferPlanner.plan(target, reference, 1000, 800, 1000, 800))
        val opening = (plan.mask as EyeBlendMask).opening
        for (p in opening) assertTrue(plan.targetRoi.contains(p.x, p.y))
        for (p in opening) { val q = plan.field.map(p.x, p.y); assertTrue(plan.referenceRoi.contains(q.x, q.y)) }
        assertTrue(plan.targetRoi.width < 300 && plan.targetRoi.height < 300)
    }

    @Test fun referenceEyeCutOffIsReported() {
        val target = SyntheticEyes.eye(EyeSide.RIGHT, 400.0, 300.0, 80.0)
        val reference = SyntheticEyes.eye(EyeSide.RIGHT, 30.0, 200.0, 100.0)
        assertEquals(PlanResult.Failure(TransferFailure.REFERENCE_EYE_CUT_OFF), EyeTransferPlanner.plan(target, reference, 1000, 800, 1000, 800))
    }

    @Test fun maskIsOneInsideZeroFarAwayAndStopsBeforeTheBrow() {
        val eye = SyntheticEyes.eye(EyeSide.RIGHT, 200.0, 200.0, 100.0)
        val m = EyeBlendMask.forEye(eye)!!
        assertEquals(1.0, m.alpha(200.0, 200.0), 1e-9)
        assertEquals(0.0, m.alpha(200.0, 300.0), 1e-9)
        assertEquals(0.0, m.alpha(350.0, 200.0), 1e-9)
        assertEquals(0.0, m.alpha(200.0, 200.0 - 0.75 * 100.0), 1e-9)
        assertTrue(m.upperReach > m.lowerReach)
        assertTrue(m.signedDistance(200.0, 200.0) < 0 && m.signedDistance(200.0, 260.0) > 0)
    }

    @Test fun normalizedLandmarksProjectConsistentlyOntoAnyDecodeSize() {
        val w = 4000; val h = 3000
        val pts = SyntheticFace.build(
            w, h,
            rightEye = SyntheticFace.EyeSpec(0.40f, 0.45f, 120f, 40f, 30f),
            leftEye = SyntheticFace.EyeSpec(0.60f, 0.45f, 120f, 40f, 30f)
        )
        val f = (FaceFeatureExtractor.extract(listOf(pts), w, h) as AnalysisResult.Success).features
        val full = EyeGeometryPx.from(f.rightEye, f.rightEyebrow, w, h)
        val quarter = EyeGeometryPx.from(f.rightEye, f.rightEyebrow, w / 4, h / 4)
        assertEquals(full.width / 4.0, quarter.width, 1e-3)
        assertEquals(full.irisRadius / 4.0, quarter.irisRadius, 1e-3)
        assertEquals(full.openness, quarter.openness, 1e-6)
        assertEquals(full.irisCenter.x / 4.0, quarter.irisCenter.x, 1e-3)
        assertEquals(240.0, full.width, 0.5)
    }

    @Test fun angleDifferenceWrapsAround() {
        assertEquals(-20.0, EyeTransferPlanner.angleDifferenceDegrees(Math.toRadians(170.0), Math.toRadians(-170.0)), 1e-9)
        assertEquals(10.0, EyeTransferPlanner.angleDifferenceDegrees(Math.toRadians(15.0), Math.toRadians(5.0)), 1e-9)
    }
}
