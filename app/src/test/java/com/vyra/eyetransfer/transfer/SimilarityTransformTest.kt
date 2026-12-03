package com.vyra.eyetransfer.transfer

import com.vyra.eyetransfer.domain.transfer.Affine2D
import com.vyra.eyetransfer.domain.transfer.EyeFrame
import com.vyra.eyetransfer.domain.transfer.LinearSolver
import com.vyra.eyetransfer.domain.transfer.Similarity2D
import com.vyra.eyetransfer.domain.transfer.Vec2
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

class SimilarityTransformTest {
    private fun assertVec(e: Vec2, a: Vec2, tol: Double = 1e-9) {
        assertEquals(e.x, a.x, tol); assertEquals(e.y, a.y, tol)
    }

    @Test fun twoPointFitMapsBothPointsExactly() {
        val s1 = Vec2(10.0, 20.0); val s2 = Vec2(50.0, 25.0)
        val d1 = Vec2(300.0, 400.0); val d2 = Vec2(220.0, 380.0)
        val s = Similarity2D.fromTwoPoints(s1, s2, d1, d2)!!
        assertVec(d1, s.apply(s1)); assertVec(d2, s.apply(s2))
    }

    @Test fun recoversKnownRotationScaleAndTranslation() {
        val angle = 0.3; val scale = 1.7
        val truth = Similarity2D(scale * cos(angle), scale * sin(angle), 12.0, -7.0)
        val a = Vec2(3.0, 4.0); val b = Vec2(-20.0, 15.0)
        val fit = Similarity2D.fromTwoPoints(a, b, truth.apply(a), truth.apply(b))!!
        assertEquals(scale, fit.scale, 1e-9)
        assertEquals(angle, fit.rotationRadians, 1e-9)
        assertVec(truth.apply(Vec2(100.0, -50.0)), fit.apply(Vec2(100.0, -50.0)))
    }

    @Test fun inverseUndoesTransform() {
        val s = Similarity2D(0.8, -0.6, 40.0, 5.0)
        val p = Vec2(17.0, -3.5)
        assertVec(p, s.inverse().apply(s.apply(p)))
        assertVec(p, s.apply(s.inverse().apply(p)))
    }

    @Test fun compositionAppliesFirstThenSecond() {
        val a = Similarity2D(cos(0.4) * 2, sin(0.4) * 2, 1.0, 2.0)
        val b = Similarity2D(cos(-1.1) * 0.5, sin(-1.1) * 0.5, -30.0, 9.0)
        val p = Vec2(5.0, 6.0)
        assertVec(b.apply(a.apply(p)), a.then(b).apply(p))
    }

    @Test fun coincidentSourcePointsGiveNull() {
        assertNull(Similarity2D.fromTwoPoints(Vec2(1.0, 1.0), Vec2(1.0, 1.0), Vec2(0.0, 0.0), Vec2(5.0, 0.0)))
    }

    @Test fun affineLeastSquaresRecoversExactAffine() {
        val truth = Affine2D(1.2, 0.3, 5.0, -0.2, 0.9, -4.0)
        val src = listOf(Vec2(0.0, 0.0), Vec2(10.0, 0.0), Vec2(0.0, 10.0), Vec2(7.0, 3.0), Vec2(-4.0, 8.0))
        val fit = Affine2D.fit(src, src.map { truth.apply(it) })!!
        val p = Vec2(33.0, -12.0)
        assertVec(truth.apply(p), fit.apply(p), 1e-8)
    }

    @Test fun affineFitRejectsCollinearPoints() {
        val src = listOf(Vec2(0.0, 0.0), Vec2(1.0, 1.0), Vec2(2.0, 2.0), Vec2(3.0, 3.0))
        assertNull(Affine2D.fit(src, src))
    }

    @Test fun linearSolverSolvesAndDetectsSingular() {
        val x = LinearSolver.solve(arrayOf(doubleArrayOf(2.0, 1.0), doubleArrayOf(1.0, 3.0)), arrayOf(doubleArrayOf(5.0), doubleArrayOf(10.0)))!!
        assertEquals(1.0, x[0][0], 1e-12); assertEquals(3.0, x[1][0], 1e-12)
        assertNull(LinearSolver.solve(arrayOf(doubleArrayOf(1.0, 2.0), doubleArrayOf(2.0, 4.0)), arrayOf(doubleArrayOf(1.0), doubleArrayOf(2.0))))
    }

    @Test fun eyeFrameRoundTripAndOrientation() {
        val outer = Vec2(100.0, 200.0); val inner = Vec2(160.0, 200.0)
        val f = EyeFrame.of(outer, inner, Vec2(130.0, 190.0), Vec2(130.0, 210.0))!!
        assertEquals(60.0, f.width, 1e-12)
        assertVec(Vec2(0.0, 1.0), f.v); assertVec(Vec2(1.0, 0.0), f.u)
        assertVec(Vec2(-0.5, 0.0), f.toLocal(outer)); assertVec(Vec2(0.5, 0.0), f.toLocal(inner))
        val p = Vec2(123.0, 187.0)
        assertVec(p, f.toWorld(f.toLocal(p)))
    }

    @Test fun eyeFrameVPointsDownEvenWhenCornersReversed() {
        val f = EyeFrame.of(Vec2(160.0, 200.0), Vec2(100.0, 200.0), Vec2(130.0, 190.0), Vec2(130.0, 210.0))!!
        assertEquals(1.0, f.v.y, 1e-12)
        assertEquals(PI, kotlin.math.abs(f.tiltRadians), 1e-12)
    }

    @Test fun eyeFrameRejectsDegenerateEye() {
        assertNull(EyeFrame.of(Vec2(1.0, 1.0), Vec2(1.0, 1.0), Vec2(1.0, 0.0), Vec2(1.0, 2.0)))
        assertNotNull(EyeFrame.of(Vec2(0.0, 0.0), Vec2(1.0, 0.0), Vec2(0.5, 0.0), Vec2(0.5, 0.0)))
    }
}
