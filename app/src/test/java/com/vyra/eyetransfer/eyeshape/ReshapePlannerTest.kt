package com.vyra.eyetransfer.eyeshape

import com.vyra.eyetransfer.domain.eyeshape.EyeAdjustments
import com.vyra.eyetransfer.domain.eyeshape.EyeReshapePlanner
import com.vyra.eyetransfer.domain.eyeshape.EyeShapeComposer
import com.vyra.eyetransfer.domain.eyeshape.GazeMode
import com.vyra.eyetransfer.domain.transfer.EyeTransferEngine
import com.vyra.eyetransfer.domain.transfer.PixelPatch
import com.vyra.eyetransfer.domain.transfer.PlanResult
import com.vyra.eyetransfer.domain.transfer.TransferParams
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReshapePlannerTest {
    @Test fun shapeWarpMapsNewLandmarksToOriginalAndPinsTheBorder() {
        val target = TiltFaces.face(-2.0)
        val reference = TiltFaces.face(8.0, openness = 0.36)
        val c = EyeShapeComposer.compose(target, null, reference, null, EyeAdjustments(), GazeMode.CENTER)!!
        val split = (target.leftEye.innerCorner.x + target.rightEye.innerCorner.x) / 2
        val plan = (EyeReshapePlanner.planShape(c.left.geometry, target.leftEye, 1000, 800, split, false) as PlanResult.Success).plan
        assertTrue(plan.targetRoi.left >= split)
        // new outer corner reads the original outer corner
        val q = plan.field.map(c.left.geometry.outerCorner.x, c.left.geometry.outerCorner.y)
        assertEquals(target.leftEye.outerCorner.x, q.x, 1.0); assertEquals(target.leftEye.outerCorner.y, q.y, 1.0)
        // region border is (almost) identity, so the faded edge has no seam
        val b = plan.field.map(plan.targetRoi.left + 1.0, plan.targetRoi.top + 1.0)
        assertEquals(plan.targetRoi.left + 1.0, b.x, 0.5); assertEquals(plan.targetRoi.top + 1.0, b.y, 0.5)
    }

    @Test fun shapeRenderOnlyTouchesTheEyeRegion() {
        val target = TiltFaces.face(0.0)
        val reference = TiltFaces.face(10.0)
        val c = EyeShapeComposer.compose(target, null, reference, null, EyeAdjustments(), GazeMode.CENTER)!!
        val split = (target.leftEye.innerCorner.x + target.rightEye.innerCorner.x) / 2
        val plan = (EyeReshapePlanner.planShape(c.left.geometry, target.leftEye, 1000, 800, split, false) as PlanResult.Success).plan
        val img = IntArray(1000 * 800) { k -> val x = k % 1000; val y = k / 1000; (0xFF shl 24) or ((x * 7 + y * 3) and 0xFF shl 16) or ((x xor y) and 0xFF shl 8) or (y and 0xFF) }
        fun crop(r: com.vyra.eyetransfer.domain.transfer.PixelRect) = PixelPatch(r, IntArray(r.width * r.height) { val x = r.left + it % r.width; val y = r.top + it / r.width; img[y * 1000 + x] })
        val out = crop(plan.targetRoi)
        val before = out.pixels.copyOf()
        val report = EyeTransferEngine.render(plan, out, crop(plan.referenceRoi), TransferParams(matchColor = false, matchTexture = false))
        assertTrue(report.changedPixels > 0)
        // outermost ring of the region is untouched
        val w = plan.targetRoi.width
        for (x in 0 until w) assertEquals(before[x], out.pixels[x])
    }
}
