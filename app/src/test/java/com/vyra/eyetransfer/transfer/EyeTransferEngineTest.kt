package com.vyra.eyetransfer.transfer

import com.vyra.eyetransfer.domain.analysis.EyeSide
import com.vyra.eyetransfer.domain.transfer.EyeTransferEngine
import com.vyra.eyetransfer.domain.transfer.EyeTransferPlanner
import com.vyra.eyetransfer.domain.transfer.PixelPatch
import com.vyra.eyetransfer.domain.transfer.PixelRect
import com.vyra.eyetransfer.domain.transfer.PlanResult
import com.vyra.eyetransfer.domain.transfer.TransferParams
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/** End-to-end pixel test of one eye on synthetic images (no Android). */
class EyeTransferEngineTest {
    private fun rgb(r: Int, g: Int, b: Int) = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    private fun r(p: Int) = p ushr 16 and 0xFF
    private fun g(p: Int) = p ushr 8 and 0xFF
    private fun b(p: Int) = p and 0xFF

    private fun paint(w: Int, h: Int, cx: Double, cy: Double, eyeW: Double, irisR: Double, iris: Int, skin: Int): IntArray {
        val px = IntArray(w * h) { skin }
        for (y in 0 until h) for (x in 0 until w) {
            val dx = (x + 0.5 - cx) / (eyeW / 2); val dy = (y + 0.5 - cy) / (eyeW * 0.16)
            val inEye = dx * dx + dy * dy <= 1.0
            if (inEye) px[y * w + x] = rgb(240, 240, 240)
            val ix = x + 0.5 - cx; val iy = y + 0.5 - cy
            if (inEye && ix * ix + iy * iy <= irisR * irisR) px[y * w + x] = iris
        }
        return px
    }

    private fun crop(full: IntArray, fw: Int, rect: PixelRect): PixelPatch {
        val out = IntArray(rect.width * rect.height)
        for (y in 0 until rect.height) for (x in 0 until rect.width) out[y * rect.width + x] = full[(rect.top + y) * fw + rect.left + x]
        return PixelPatch(rect, out)
    }

    @Test fun irisOfReferenceAppearsAtTargetIrisAndOutsideIsUntouched() {
        val tw = 300; val th = 200; val rw = 600; val rh = 400
        val target = SyntheticEyes.eye(EyeSide.RIGHT, 150.0, 100.0, 80.0, irisRatio = 0.2)
        val reference = SyntheticEyes.eye(EyeSide.RIGHT, 300.0, 200.0, 160.0, irisRatio = 0.2, tiltDeg = 15.0)
        val skin = rgb(200, 160, 140)
        val tImg = paint(tw, th, 150.0, 100.0, 80.0, 16.0, rgb(110, 60, 20), skin)
        val rImg = paint(rw, rh, 300.0, 200.0, 160.0, 32.0, rgb(30, 90, 200), skin)
        val plan = (EyeTransferPlanner.plan(target, reference, tw, th, rw, rh) as PlanResult.Success).plan
        val tPatch = crop(tImg, tw, plan.targetRoi)
        val original = tPatch.pixels.copyOf()
        val report = EyeTransferEngine.render(plan, tPatch, crop(rImg, rw, plan.referenceRoi), TransferParams(matchColor = false, matchTexture = false))
        assertTrue(report.changedPixels > 0)
        assertEquals(0.5, report.scale, 1e-9)
        val c = tPatch.pixels[(100 - plan.targetRoi.top) * plan.targetRoi.width + (150 - plan.targetRoi.left)]
        assertTrue("iris centre must take the Reference iris colour, was ${r(c)},${g(c)},${b(c)}", b(c) > 150 && r(c) < 80)
        var untouched = 0
        for (k in original.indices) {
            val x = plan.targetRoi.left + k % plan.targetRoi.width + 0.5
            val y = plan.targetRoi.top + k / plan.targetRoi.width + 0.5
            if ((plan.mask as com.vyra.eyetransfer.domain.transfer.EyeBlendMask).alpha(x, y) == 0.0) { assertEquals(original[k], tPatch.pixels[k]); untouched++ }
        }
        assertTrue(untouched > 0)
    }

    @Test fun colourMatchingAdaptsReferenceSkinToTargetSkin() {
        val tw = 300; val th = 200
        val eye = SyntheticEyes.eye(EyeSide.LEFT, 150.0, 100.0, 80.0)
        val tSkin = rgb(200, 160, 140)
        val rSkin = rgb(120, 140, 180)
        val tImg = paint(tw, th, 150.0, 100.0, 80.0, 16.0, rgb(110, 60, 20), tSkin)
        val rImg = paint(tw, th, 150.0, 100.0, 80.0, 16.0, rgb(30, 90, 200), rSkin)
        val plan = (EyeTransferPlanner.plan(eye, eye, tw, th, tw, th) as PlanResult.Success).plan
        val matched = crop(tImg, tw, plan.targetRoi)
        EyeTransferEngine.render(plan, matched, crop(rImg, tw, plan.referenceRoi), TransferParams(matchColor = true, matchTexture = false))
        val raw = crop(tImg, tw, plan.targetRoi)
        EyeTransferEngine.render(plan, raw, crop(rImg, tw, plan.referenceRoi), TransferParams(matchColor = false, matchTexture = false))
        val k = (100 - 22 - plan.targetRoi.top) * plan.targetRoi.width + (150 - plan.targetRoi.left)
        val dMatched = abs(r(matched.pixels[k]) - r(tSkin)) + abs(b(matched.pixels[k]) - b(tSkin))
        val dRaw = abs(r(raw.pixels[k]) - r(tSkin)) + abs(b(raw.pixels[k]) - b(tSkin))
        assertTrue("matched=$dMatched raw=$dRaw", dMatched < 12 && dRaw > 60)
    }

    @Test fun strengthBlendsLinearly() {
        val tw = 200; val th = 140
        val eye = SyntheticEyes.eye(EyeSide.RIGHT, 100.0, 70.0, 60.0)
        val tImg = IntArray(tw * th) { rgb(100, 100, 100) }
        val rImg = IntArray(tw * th) { rgb(200, 200, 200) }
        val plan = (EyeTransferPlanner.plan(eye, eye, tw, th, tw, th) as PlanResult.Success).plan
        val half = crop(tImg, tw, plan.targetRoi)
        EyeTransferEngine.render(plan, half, crop(rImg, tw, plan.referenceRoi), TransferParams(strength = 0.5f, matchColor = false, matchTexture = false))
        val v = r(half.pixels[(70 - plan.targetRoi.top) * plan.targetRoi.width + (100 - plan.targetRoi.left)])
        assertTrue("got $v", abs(v - 150) <= 1)
    }

    @Test fun bilinearSamplingUsesPixelCentres() {
        val p = PixelPatch(PixelRect(10, 10, 12, 11), intArrayOf(rgb(0, 0, 0), rgb(100, 200, 50)))
        val out = FloatArray(3)
        assertTrue(p.sample(10.5, 10.5, out)); assertEquals(0f, out[0], 1e-4f)
        assertTrue(p.sample(11.5, 10.5, out)); assertEquals(100f, out[0], 1e-4f)
        assertTrue(p.sample(11.0, 10.5, out)); assertEquals(50f, out[0], 1e-4f); assertEquals(100f, out[1], 1e-4f)
        assertTrue(!p.sample(5.0, 10.5, out))
    }
}
