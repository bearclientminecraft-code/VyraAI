package com.vyra.eyetransfer.video

import com.vyra.eyetransfer.domain.analysis.EyeSide
import com.vyra.eyetransfer.domain.transfer.Vec2
import com.vyra.eyetransfer.domain.videotracking.BlinkTracker
import com.vyra.eyetransfer.domain.videotracking.GazeTracker
import com.vyra.eyetransfer.domain.videotracking.HeadRotation
import com.vyra.eyetransfer.domain.videotracking.LidState
import com.vyra.eyetransfer.domain.videotracking.OneEuroFilter
import com.vyra.eyetransfer.domain.videotracking.TrackStatus
import com.vyra.eyetransfer.domain.videotracking.TrackerConfig
import com.vyra.eyetransfer.domain.videotracking.VideoFaceTracker
import com.vyra.eyetransfer.domain.videotracking.WeightRamp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.random.Random

class VideoTrackingTest {
    private val frameUs = 33_333L

    /** Openness profile of a blink: open, closing, closed, opening (30 fps). */
    private fun runBlink(tracker: BlinkTracker, profile: List<Double>, startUs: Long): List<com.vyra.eyetransfer.domain.videotracking.BlinkSample> =
        profile.mapIndexed { i, o -> tracker.update(0.08 * o, startUs + i * frameUs) }

    @Test fun blink_states_and_count() {
        val b = BlinkTracker()
        runBlink(b, List(45) { 1.0 }, 0) // learn open level
        val s = runBlink(b, listOf(1.0, 0.8, 0.5, 0.2, 0.05, 0.0, 0.0, 0.1, 0.4, 0.7, 0.9, 1.0, 1.0), 45 * frameUs)
        assertEquals(LidState.OPEN, s[0].state)
        assertTrue(s.subList(1, 4).any { it.state == LidState.CLOSING })
        assertEquals(LidState.CLOSED, s[5].state)
        assertTrue(s.subList(7, 10).any { it.state == LidState.OPENING })
        assertTrue(s[5].openness < 0.05)
        assertEquals(1, b.blinks)
    }

    @Test fun partial_closure_is_not_a_blink() {
        val b = BlinkTracker()
        runBlink(b, List(45) { 1.0 }, 0)
        val s = runBlink(b, List(20) { 0.55 } + List(10) { 1.0 }, 45 * frameUs)
        assertTrue(s.subList(5, 18).all { it.state == LidState.PARTIALLY_CLOSED })
        assertEquals(0, b.blinks)
    }

    @Test fun fast_blink_of_three_frames_is_detected() {
        val b = BlinkTracker()
        runBlink(b, List(45) { 1.0 }, 0)
        runBlink(b, listOf(1.0, 0.3, 0.05, 0.3, 1.0, 1.0), 45 * frameUs)
        assertEquals(1, b.blinks)
    }

    @Test fun long_closure_counts_separately() {
        val b = BlinkTracker()
        runBlink(b, List(45) { 1.0 }, 0)
        runBlink(b, List(60) { 0.0 } + List(5) { 1.0 }, 45 * frameUs)
        assertEquals(0, b.blinks); assertEquals(1, b.longClosures)
    }

    @Test fun asymmetric_blink_one_eye_only() {
        val t = VideoFaceTracker(TrackerConfig(smoothing = 0.0))
        var time = 0L
        repeat(45) { t.update(listOf(SyntheticHead.face()), 1000, 1000, time); time += frameUs }
        var closedLeft = false; var rightStayedOpen = true
        for (o in listOf(0.6, 0.2, 0.0, 0.0, 0.3, 0.8, 1.0, 1.0)) {
            val s = t.update(listOf(SyntheticHead.face(openLeft = o)), 1000, 1000, time); time += frameUs
            if (s.left!!.blink.state == LidState.CLOSED) closedLeft = true
            if (s.right!!.blink.openness < 0.8) rightStayedOpen = false
        }
        assertTrue(closedLeft); assertTrue(rightStayedOpen)
        assertEquals(0, t.bothEyeBlinks)
    }

    @Test fun head_rotation_0_to_100_both_directions() {
        val report = StringBuilder()
        for (sign in listOf(1.0, -1.0)) {
            var prevFar = 2.0
            for (deg in listOf(0, 15, 30, 45, 60, 75, 90, 100)) {
                val t = VideoFaceTracker(TrackerConfig(smoothing = 0.6))
                // learn frontal eye size first, then turn
                var time = 0L
                repeat(10) { t.update(listOf(SyntheticHead.face()), 1000, 1000, time); time += frameUs }
                // a real head turns over several frames; the pose filter settles on the new angle
                var s = t.update(listOf(SyntheticHead.face(yawDeg = sign * deg)), 1000, 1000, time)
                repeat(15) { time += frameUs; s = t.update(listOf(SyntheticHead.face(yawDeg = sign * deg)), 1000, 1000, time) }
                val pose = s.pose
                assertNotNull(pose)
                val far = if (sign > 0) EyeSide.LEFT else EyeSide.RIGHT
                val near = if (far == EyeSide.LEFT) EyeSide.RIGHT else EyeSide.LEFT
                val est = pose!!.yawDeg
                if (deg <= 90) assertEquals("yaw estimate at $deg", sign * deg, est, 3.0)
                else assertTrue("beyond 90 the estimate folds back, never claims 100: $est", abs(est) < 90.0)
                if (deg > 0) assertEquals("sign at $deg", sign, Math.signum(est), 0.0)
                val vFar = s.features?.let { s.eye(far)?.visibility } ?: 0.0
                val vNear = s.features?.let { s.eye(near)?.visibility } ?: 0.0
                assertTrue("far eye visibility must not grow with rotation", vFar <= prevFar + 1e-9)
                prevFar = vFar
                if (deg <= 30) { assertTrue("far at $deg: $vFar", vFar > 0.9); assertTrue("near at $deg: $vNear", vNear > 0.9) }
                if (deg >= 65) assertEquals("far eye hidden at $deg", 0.0, vFar, 0.05)
                if (deg in 45..75) assertTrue("near eye still used at $deg: $vNear", vNear > 0.5)
                if (deg >= 100) assertTrue("near eye at 100 deg is strongly reduced: $vNear", vNear < 0.7)
                report.append("${sign * deg}: est=${"%.1f".format(est)} far=${"%.2f".format(vFar)} near=${"%.2f".format(vNear)}\n")
            }
        }
        println(report)
    }

    @Test fun gaze_directions_and_blink_fade() {
        val g = GazeTracker()
        var time = 0L
        repeat(60) { g.sample(Vec2(0.0, 0.0), 1.0, time); time += frameUs }
        for ((v, label) in listOf(Vec2(-0.12, 0.0) to "left", Vec2(0.12, 0.0) to "right", Vec2(0.0, -0.05) to "up", Vec2(0.0, 0.05) to "down")) {
            val s = g.sample(v, 1.0, time); time += frameUs
            assertEquals(label, v.x, s.deviation.x, 0.02); assertEquals(label, v.y, s.deviation.y, 0.02)
            repeat(3) { g.sample(Vec2(0.0, 0.0), 1.0, time); time += frameUs }
        }
        // look right, then blink: the deviation is not re-measured and fades out instead of jumping
        val before = g.sample(Vec2(0.1, 0.0), 1.0, time).deviation.x; time += frameUs
        val during = g.sample(Vec2(-0.3, 0.2), 0.1, time); time += frameUs
        assertFalse(during.measured)
        assertTrue(abs(during.deviation.x) < abs(before) && during.deviation.x > 0)
    }

    @Test fun one_euro_removes_jitter_but_follows_fast_motion() {
        val f = OneEuroFilter(1.5, 8.0)
        val rnd = Random(1)
        var t = 0L
        val out = ArrayList<Double>()
        repeat(90) { out += f.filter(100.0 + rnd.nextDouble(-2.0, 2.0), t, 300.0); t += frameUs }
        val sd = out.drop(30).let { v -> val m = v.average(); kotlin.math.sqrt(v.sumOf { (it - m) * (it - m) } / v.size) }
        assertTrue("jitter std $sd", sd < 0.6)
        // fast step of 60 px (saccade-like): within 3 frames most of it is followed
        var y = 0.0
        repeat(3) { y = f.filter(160.0, t, 300.0); t += frameUs }
        assertTrue("lag too big: $y", y > 145.0)
    }

    @Test fun tracker_keeps_identity_and_handles_loss() {
        val t = VideoFaceTracker(TrackerConfig(holdUs = 150_000))
        var time = 0L
        repeat(10) { t.update(listOf(SyntheticHead.face()), 1000, 1000, time); time += frameUs }
        // a second person appears far away: the target stays the same
        val s = t.update(listOf(SyntheticHead.face(dx = 0.35, dy = 0.3), SyntheticHead.face(dx = 0.005)), 1000, 1000, time); time += frameUs
        assertTrue(s.features!!.leftEye.innerCorner.x < 0.6f)
        // target hidden, only the other face is visible: never switch to it
        val held = t.update(listOf(SyntheticHead.face(dx = 0.35, dy = 0.3)), 1000, 1000, time); time += frameUs
        assertEquals(TrackStatus.HOLDING, held.status)
        var last = held
        repeat(8) { last = t.update(emptyList(), 1000, 1000, time); time += frameUs }
        assertEquals(TrackStatus.LOST, last.status)
        assertNull(last.features)
        val back = t.update(listOf(SyntheticHead.face(dx = 0.01)), 1000, 1000, time)
        assertEquals(TrackStatus.TRACKING, back.status)
        assertTrue(back.reacquired)
        assertEquals(1, t.reacquisitions)
    }

    @Test fun weight_ramp_fades_instead_of_jumping() {
        val r = WeightRamp(upPerSec = 3.0, downPerSec = 8.0)
        var time = 0L
        r.update(0.0, time)
        val ups = (1..12).map { time += frameUs; r.update(1.0, time) }
        assertTrue(ups.zipWithNext().all { (a, b) -> b - a <= 0.11 })
        assertEquals(1.0, ups.last(), 1e-9)
        time += frameUs
        assertTrue(r.update(0.0, time) > 0.7)
    }

    @Test fun nose_hides_far_eye_from_landmarks() {
        val f = SyntheticHead.face(yawDeg = 55.0)
        assertTrue(HeadRotation.noseCover(EyeSide.LEFT, f.points, 1000, 1000, 20.0) > 0.5)
        assertEquals(0.0, HeadRotation.noseCover(EyeSide.RIGHT, f.points, 1000, 1000, 20.0), 1e-9)
    }
}
