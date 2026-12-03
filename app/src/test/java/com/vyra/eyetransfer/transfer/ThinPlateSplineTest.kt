package com.vyra.eyetransfer.transfer

import com.vyra.eyetransfer.domain.transfer.Affine2D
import com.vyra.eyetransfer.domain.transfer.PixelRect
import com.vyra.eyetransfer.domain.transfer.ThinPlateSpline
import com.vyra.eyetransfer.domain.transfer.Vec2
import com.vyra.eyetransfer.domain.transfer.WarpField
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ThinPlateSplineTest {
    private val src = listOf(
        Vec2(0.0, 0.0), Vec2(100.0, 0.0), Vec2(100.0, 80.0), Vec2(0.0, 80.0),
        Vec2(50.0, 40.0), Vec2(25.0, 60.0), Vec2(75.0, 20.0)
    )

    @Test fun interpolatesControlPointsExactly() {
        val dst = src.mapIndexed { i, p -> Vec2(p.x * 1.1 + (i % 3) * 2.0, p.y * 0.9 - (i % 2) * 3.0) }
        val tps = ThinPlateSpline.fit(src, dst)!!
        for (i in src.indices) {
            val q = tps.map(src[i])
            assertEquals(dst[i].x, q.x, 1e-6); assertEquals(dst[i].y, q.y, 1e-6)
        }
    }

    @Test fun reproducesAnAffineMapEverywhere() {
        val a = Affine2D(0.9, -0.2, 30.0, 0.15, 1.1, -12.0)
        val tps = ThinPlateSpline.fit(src, src.map { a.apply(it) })!!
        for (p in listOf(Vec2(13.0, 77.0), Vec2(-40.0, 120.0), Vec2(250.0, -30.0))) {
            val e = a.apply(p); val q = tps.map(p)
            assertEquals(e.x, q.x, 1e-6); assertEquals(e.y, q.y, 1e-6)
        }
    }

    @Test fun resolutionIndependent() {
        val dst = src.map { Vec2(it.x + 5 * kotlin.math.sin(it.y / 20), it.y + 3 * kotlin.math.cos(it.x / 30)) }
        val k = 7.5
        val small = ThinPlateSpline.fit(src, dst)!!
        val big = ThinPlateSpline.fit(src.map { it * k }, dst.map { it * k })!!
        val p = Vec2(33.0, 44.0)
        val qs = small.map(p); val qb = big.map(p * k)
        assertEquals(qs.x * k, qb.x, 1e-6); assertEquals(qs.y * k, qb.y, 1e-6)
    }

    @Test fun regularizationSmoothsButStaysClose() {
        val dst = src.toMutableList()
        dst[4] = Vec2(60.0, 40.0)
        val exact = ThinPlateSpline.fit(src, dst, 0.0)!!
        val smooth = ThinPlateSpline.fit(src, dst, 0.5)!!
        assertEquals(60.0, exact.map(src[4]).x, 1e-6)
        val sx = smooth.map(src[4]).x
        assertTrue("smoothed point must move less than the exact one", sx < 60.0 && sx > 50.0)
    }

    @Test fun duplicateSourcePointsAreSingularWithoutRegularization() {
        val s = src + src[2]
        assertNull(ThinPlateSpline.fit(s, s, 0.0))
        assertTrue(ThinPlateSpline.fit(s, s, 0.01) != null)
    }

    @Test fun warpFieldInterpolatesTheFunctionAndDetectsFolds() {
        val rect = PixelRect(10, 20, 110, 100)
        val lin = WarpField.build(rect, 4) { x, y -> Vec2(2 * x + 3, 2 * y - 1) }
        val q = lin.map(57.3, 61.9)
        assertEquals(2 * 57.3 + 3, q.x, 1e-9); assertEquals(2 * 61.9 - 1, q.y, 1e-9)
        assertEquals(1.0, lin.minRelativeJacobian(4.0), 1e-9)
        val mirrored = WarpField.build(rect, 4) { x, y -> Vec2(-x, y) }
        assertTrue(mirrored.minRelativeJacobian(1.0) < 0.0)
    }

    @Test fun pixelRectEnclosingClampsToImage() {
        val r = PixelRect.enclosing(listOf(Vec2(-5.0, 3.2), Vec2(40.7, 120.0)), 2.0, 30, 100)
        assertEquals(PixelRect(0, 1, 30, 100), r)
    }
}
