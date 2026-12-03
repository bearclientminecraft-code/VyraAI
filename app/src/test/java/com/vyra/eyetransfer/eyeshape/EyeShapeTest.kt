package com.vyra.eyetransfer.eyeshape

import com.vyra.eyetransfer.domain.analysis.EyeSide
import com.vyra.eyetransfer.domain.eyeanalysis.EyeAnalyzer
import com.vyra.eyetransfer.domain.eyeanalysis.FaceFrame
import com.vyra.eyetransfer.domain.eyeshape.EyeAdjustments
import com.vyra.eyetransfer.domain.eyeshape.EyeShape
import com.vyra.eyetransfer.domain.eyeshape.EyeShapeComposer
import com.vyra.eyetransfer.domain.eyeshape.GazeMode
import com.vyra.eyetransfer.domain.eyeshape.IrisPlacement
import com.vyra.eyetransfer.domain.transfer.Vec2
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EyeShapeTest {
    @Test fun decomposeAndPlaceReproduceTheLandmarks() {
        val g = TiltFaces.face(7.0, rollDeg = 12.0)
        val f = FaceFrame.of(g, null)!!
        for (side in EyeSide.entries) {
            val e = g.eye(side)
            val s = EyeShape.of(e, f)!!
            assertEquals(7.0, s.tiltDeg, 1e-6)
            assertEquals(-0.5, s.upper.last().x, 1e-9); assertEquals(0.5, s.upper.first().x, 1e-9)
            assertEquals(0.0, s.upper.first().y, 1e-9)
            for (i in e.upperLid.indices) {
                val p = EyeShape.place(s.upper[i], s.innerCorner, s.width, s.tiltDeg, f, side)
                assertEquals(e.upperLid[i].x, p.x, 1e-6); assertEquals(e.upperLid[i].y, p.y, 1e-6)
            }
        }
    }

    @Test fun tiltChangeKeepsInnerCornerAndMovesOuterCornerAndLids() {
        val g = TiltFaces.face(0.0)
        val f = FaceFrame.of(g, null)!!
        val s = EyeShape.of(g.leftEye, f)!!
        val flat = s.upper.map { EyeShape.place(it, s.innerCorner, s.width, 0.0, f, EyeSide.LEFT) }
        val tilted = s.upper.map { EyeShape.place(it, s.innerCorner, s.width, 8.0, f, EyeSide.LEFT) }
        assertEquals(flat.last().x, tilted.last().x, 1e-9); assertEquals(flat.last().y, tilted.last().y, 1e-9) // inner corner
        assertTrue(tilted.first().y < flat.first().y - 5) // outer corner up (image y down)
        // shear, not rotation: x positions are unchanged
        for (i in flat.indices) assertEquals(flat[i].x, tilted[i].x, 1e-9)
    }

    @Test fun composerTransfersReferenceTiltAndShape() {
        val target = TiltFaces.face(-3.0, openness = 0.28)
        val reference = TiltFaces.face(8.0, rollDeg = -15.0, eyeWidth = 160.0, iod = 352.0, openness = 0.34)
        val c = EyeShapeComposer.compose(target, null, reference, null, EyeAdjustments(), GazeMode.CENTER)!!
        val a = EyeAnalyzer.analyze(c.geometry(1000, 800), null)!!
        assertEquals(8.0, a.left.canthalTiltDeg, 1e-6)
        assertEquals(8.0, a.right.canthalTiltDeg, 1e-6)
        assertEquals(0.34, a.left.aspectRatio, 0.01)
        assertEquals(8.0, c.left.automaticTiltDeg, 1e-6)
        assertEquals(-3.0, c.left.targetTiltDeg, 1e-6)
        // inner corners stay where the Target had them
        assertEquals(target.leftEye.innerCorner.x, c.left.geometry.innerCorner.x, 1e-6)
        assertEquals(target.leftEye.innerCorner.y, c.left.geometry.innerCorner.y, 1e-6)
    }

    @Test fun manualTiltOffsetAndZeroStrength() {
        val target = TiltFaces.face(2.0)
        val reference = TiltFaces.face(9.0)
        val off = EyeShapeComposer.compose(target, null, reference, null, EyeAdjustments(tiltOffsetDeg = -4f), GazeMode.PRESERVE_TARGET)!!
        assertEquals(5.0, EyeAnalyzer.analyze(off.geometry(1000, 800), null)!!.canthalTiltDeg, 1e-6)
        val none = EyeShapeComposer.compose(target, null, reference, null, EyeAdjustments(shapeStrength = 0f), GazeMode.PRESERVE_TARGET)!!
        for (i in target.leftEye.upperLid.indices) {
            assertEquals(target.leftEye.upperLid[i].x, none.left.geometry.upperLid[i].x, 1e-6)
            assertEquals(target.leftEye.upperLid[i].y, none.left.geometry.upperLid[i].y, 1e-6)
        }
    }

    @Test fun gazeIsNotCopiedFromTheReferenceByDefault() {
        val target = TiltFaces.face(0.0)
        val reference = TiltFaces.face(6.0, irisOffset = 0.2) // Reference looks to the side
        val center = EyeShapeComposer.compose(target, null, reference, null, EyeAdjustments(), GazeMode.CENTER)!!
        val keepRef = EyeShapeComposer.compose(target, null, reference, null, EyeAdjustments(), GazeMode.PRESERVE_REFERENCE)!!
        val ac = EyeAnalyzer.analyze(center.geometry(1000, 800), null)!!
        val ar = EyeAnalyzer.analyze(keepRef.geometry(1000, 800), null)!!
        assertTrue(Math.abs(ac.left.irisPosition.x) < 0.1 && Math.abs(ac.right.irisPosition.x) < 0.1)
        assertTrue(ar.left.irisPosition.x > 0.3)
    }

    @Test fun irisPlacementFollowsAnatomy() {
        val upper = listOf(Vec2(0.5, 0.0), Vec2(0.25, 0.14), Vec2(0.0, 0.17), Vec2(-0.25, 0.14), Vec2(-0.5, 0.0))
        val lower = listOf(Vec2(0.5, 0.0), Vec2(0.25, -0.12), Vec2(0.0, -0.15), Vec2(-0.25, -0.12), Vec2(-0.5, 0.0))
        val r = 0.22
        val c = IrisPlacement.place(upper, lower, r, GazeMode.CENTER, Vec2(0.3, 0.5), Vec2(-0.3, 0.5), Vec2(0.0, 0.0))
        assertEquals(IrisPlacement.NASAL_BIAS, c.x, 1e-9)
        val up = EyeShape.lidY(upper, c.x)
        val coverage = c.y + r - up
        assertTrue("upper lid covers 10..45 % of the radius, was ${coverage / r}", coverage >= 0.1 * r - 1e-9 && coverage <= 0.45 * r + 1e-9)
        // far to the side is limited so sclera stays visible
        val side = IrisPlacement.place(upper, lower, r, GazeMode.PRESERVE_TARGET, Vec2(0.49, 0.5), Vec2(0.0, 0.5), Vec2(0.0, 0.0))
        assertEquals(0.5 - 0.85 * r, side.x, 1e-9)
        val keep = IrisPlacement.place(upper, lower, r, GazeMode.PRESERVE_REFERENCE, Vec2(0.0, 0.5), Vec2(-0.1, 0.5), Vec2(0.0, 0.0))
        assertEquals(-0.1, keep.x, 1e-9)
        assertEquals((EyeShape.lidY(upper, -0.1) + EyeShape.lidY(lower, -0.1)) / 2, keep.y, 1e-9)
    }

    @Test fun lidShapeKeepsCornersAndPeak() {
        val lid = listOf(Vec2(0.5, 0.0), Vec2(0.25, 0.1), Vec2(0.0, 0.16), Vec2(-0.25, 0.1), Vec2(-0.5, 0.0))
        val flat = EyeShapeComposer.lidShape(lid, 1.0, upperLid = true)
        assertEquals(0.0, flat.first().y, 1e-12); assertEquals(0.16, flat[2].y, 1e-12)
        assertTrue(flat[1].y > lid[1].y)
        val round = EyeShapeComposer.lidShape(lid, -1.0, upperLid = true)
        assertTrue(round[1].y < lid[1].y)
    }
}
