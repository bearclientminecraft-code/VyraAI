package com.vyra.eyetransfer.video

import com.vyra.eyetransfer.domain.analysis.AnalysisResult
import com.vyra.eyetransfer.domain.analysis.FaceFeatureExtractor
import com.vyra.eyetransfer.domain.occlusion.OcclusionComposer
import com.vyra.eyetransfer.domain.occlusion.OcclusionMask
import com.vyra.eyetransfer.domain.occlusion.OcclusionTemporalFilter
import com.vyra.eyetransfer.domain.transfer.FaceGeometryPx
import com.vyra.eyetransfer.domain.transfer.PixelRect
import com.vyra.eyetransfer.domain.transfer.Vec2
import com.vyra.eyetransfer.domain.videorender.AvInterleave
import com.vyra.eyetransfer.domain.videorender.DecodedFrame
import com.vyra.eyetransfer.domain.videorender.FrameOutput
import com.vyra.eyetransfer.domain.videorender.FramePixels
import com.vyra.eyetransfer.domain.videorender.FrameSource
import com.vyra.eyetransfer.domain.videorender.LandmarkSource
import com.vyra.eyetransfer.domain.videorender.RenderOutcome
import com.vyra.eyetransfer.domain.videorender.VideoRenderPipeline
import com.vyra.eyetransfer.domain.videorender.VideoStreamInfo
import com.vyra.eyetransfer.domain.videorender.VideoTimeline
import com.vyra.eyetransfer.domain.videotracking.RawFace
import com.vyra.eyetransfer.domain.videotracking.TrackerConfig
import com.vyra.eyetransfer.domain.videotracking.VideoFaceTracker
import com.vyra.eyetransfer.domain.videotransfer.ReferenceEyeProfile
import com.vyra.eyetransfer.domain.videotransfer.VideoFrameProcessor
import com.vyra.eyetransfer.domain.videotransfer.VideoShapeSettings
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class VideoPipelineTest {
    private val n = SyntheticHead.SIZE

    private fun reference(): ReferenceEyeProfile {
        val f = (FaceFeatureExtractor.extract(listOf(SyntheticHead.face(openLeft = 1.3, openRight = 1.3).points), n, n) as AnalysisResult.Success).features
        return ReferenceEyeProfile(FaceGeometryPx.from(f, n, n), null)
    }

    private class FakeSource(val pts: List<Long>, val failAt: Int = -1) : FrameSource {
        var closed = false; var i = 0
        override val info = VideoStreamInfo(SyntheticHead.SIZE, SyntheticHead.SIZE, pts.last(), 30.0, 0, true)
        override fun next(): DecodedFrame? {
            if (i == failAt) throw IllegalStateException("decoder error")
            return pts.getOrNull(i++)?.let { DecodedFrame(it, SyntheticHead.SIZE, SyntheticHead.SIZE, SyntheticHead.image()) }
        }
        override fun close() { closed = true }
    }
    private class FakeLandmarks(val faces: (Long) -> List<RawFace>) : LandmarkSource {
        var closed = false
        override fun detect(frame: DecodedFrame) = faces(frame.ptsUs)
        override fun close() { closed = true }
    }
    private class FakeOutput : FrameOutput {
        val written = ArrayList<Long>(); val frames = ArrayList<IntArray>()
        var finished = false; var aborted = false; var closed = false
        override fun write(frame: DecodedFrame) { written += frame.ptsUs; frames += frame.argb.copyOf() }
        override fun finish(): Boolean { finished = true; return true }
        override fun abort() { aborted = true }
        override fun close() { closed = true }
    }

    private fun pipeline(src: FakeSource, out: FakeOutput, lm: FakeLandmarks = FakeLandmarks { listOf(SyntheticHead.face()) }, cancel: () -> Boolean = { false }) =
        VideoRenderPipeline(src, lm, null, out, VideoFrameProcessor(reference(), VideoShapeSettings()), TrackerConfig(), cancel)

    @Test fun timestamps_including_variable_frame_rate_are_kept() {
        val pts = listOf(0L, 33_366, 66_733, 116_733, 133_400, 200_066, 233_433) // irregular (VFR)
        val out = FakeOutput()
        val r = pipeline(FakeSource(pts), out).run()
        assertTrue(r is RenderOutcome.Completed)
        assertEquals(pts, out.written)
        assertTrue(out.finished); assertFalse(out.aborted); assertTrue(out.closed)
        val s = (r as RenderOutcome.Completed).stats
        assertEquals(pts.size, s.framesProcessed); assertEquals(pts.first(), s.firstPtsUs); assertEquals(pts.last(), s.lastPtsUs)
        assertTrue(VideoTimeline.isVariable(pts))
    }

    @Test fun eye_shape_is_really_applied_to_frames() {
        val out = FakeOutput()
        val r = pipeline(FakeSource((0 until 20).map { it * 33_333L }), out).run() as RenderOutcome.Completed
        assertTrue(r.stats.framesTransferred > 10)
        val orig = SyntheticHead.image()
        val changed = out.frames.last().indices.count { out.frames.last()[it] != orig[it] }
        assertTrue("pixels changed: $changed", changed > 200)
    }

    @Test fun cancel_aborts_releases_and_does_not_finish() {
        val src = FakeSource((0 until 50).map { it * 33_333L }); val out = FakeOutput(); val lm = FakeLandmarks { listOf(SyntheticHead.face()) }
        var calls = 0
        val r = pipeline(src, out, lm) { ++calls > 5 }.run()
        assertTrue(r is RenderOutcome.Cancelled)
        assertTrue(out.aborted); assertFalse(out.finished)
        assertTrue(src.closed && lm.closed && out.closed)
    }

    @Test fun decoder_error_fails_and_releases() {
        val src = FakeSource((0 until 10).map { it * 33_333L }, failAt = 4); val out = FakeOutput()
        val r = pipeline(src, out).run()
        assertTrue(r is RenderOutcome.Failed)
        assertTrue(out.aborted && src.closed && out.closed); assertFalse(out.finished)
    }

    @Test fun no_face_keeps_original_pixels() {
        val out = FakeOutput()
        pipeline(FakeSource(listOf(0L, 33_333, 66_666)), out, FakeLandmarks { emptyList() }).run()
        val orig = SyntheticHead.image()
        out.frames.forEach { assertArrayEquals(orig, it) }
    }

    @Test fun hand_over_both_eyes_keeps_original_and_recovers_after() {
        val proc = VideoFrameProcessor(reference(), VideoShapeSettings())
        val tracker = VideoFaceTracker()
        val full = OcclusionMask(PixelRect(0, 0, n, n), 4, 4, FloatArray(16) { 1f })
        val orig = SyntheticHead.image()
        var t = 0L
        var lastFree = 0
        for (i in 0 until 40) {
            val img = SyntheticHead.image()
            val track = tracker.update(listOf(SyntheticHead.face()), n, n, t)
            val hand = i in 15..24
            proc.process(img, n, n, track, if (hand) full else null)
            val changed = img.indices.count { img[it] != orig[it] }
            if (hand && i > 16) assertEquals("hand frame $i must stay original", 0, changed)
            if (!hand) lastFree = changed
            t += 33_333
        }
        assertTrue("transfer resumes after the hand: $lastFree", lastFree > 200)
    }

    @Test fun hand_over_one_eye_only_protects_that_eye() {
        val proc = VideoFrameProcessor(reference(), VideoShapeSettings())
        val tracker = VideoFaceTracker()
        val orig = SyntheticHead.image()
        // left half of the image = the subject's RIGHT eye is covered
        val mask = OcclusionMask(PixelRect(0, 0, n / 2, n), 2, 2, FloatArray(4) { 1f })
        var img = orig
        var t = 0L
        repeat(15) { img = SyntheticHead.image(); proc.process(img, n, n, tracker.update(listOf(SyntheticHead.face()), n, n, t), mask); t += 33_333 }
        var leftChanged = 0; var rightChanged = 0
        for (k in img.indices) if (img[k] != orig[k]) { if (k % n < n / 2 - 2) leftChanged++ else if (k % n > n / 2 + 2) rightChanged++ }
        assertEquals(0, leftChanged); assertTrue(rightChanged > 100)
    }

    @Test fun occlusion_partial_and_temporal() {
        val m = OcclusionMask(PixelRect(0, 0, 10, 10), 2, 1, floatArrayOf(1f, 0f))
        assertTrue(m.at(1.0, 5.0) > 0.99); assertTrue(m.at(9.0, 5.0) < 0.01)
        val orig = IntArray(100) { 0xFF000000.toInt() }; val rendered = IntArray(100) { -1 }
        OcclusionComposer.compose(PixelRect(0, 0, 10, 10), orig, rendered, m, null)
        assertEquals(orig[10], rendered[10]); assertEquals(-1, rendered[19])
        val f = OcclusionTemporalFilter(80_000)
        assertEquals(1f, f.update(m, 0)!!.values[0]) // appears at once
        val later = f.update(null, 33_333)!!.at(1.0, 5.0)
        assertTrue(later in 0.5..0.75) // fades, no flicker
        assertTrue((f.update(null, 400_000)?.at(1.0, 5.0) ?: 0.0) < 0.05)
        assertEquals(0.8f, OcclusionMask.combine(0.1f, 0.2f, 1f), 1e-6f) // hand hull, not face skin
        assertEquals(0.1f, OcclusionMask.combine(0.1f, 0.95f, 1f), 0.06f) // gap between fingers
    }

    @Test fun closed_target_eye_closes_reference_shape() {
        val e = reference().geometry.leftEye
        val c = VideoFrameProcessor.closeTo(e, 0.0)
        assertTrue(c.openness < 1e-6)
        assertEquals(e.width, c.width, 1e-9)
        assertEquals(e.openness * 0.5, VideoFrameProcessor.closeTo(e, 0.5).openness, 1e-6)
    }

    @Test fun yuv_roundtrip_and_strided_layouts() {
        val w = 16; val h = 8
        val argb = IntArray(w * h) { i -> (0xFF shl 24) or ((100 + (i % w) * 6) shl 16) or (90 shl 8) or (150 + (i / w) * 8) } // smooth image (real video)
        // NV12-like: interleaved chroma with pixel stride 2, row stride padded
        val yRow = 20; val uvRow = 20
        val y = ByteArray(yRow * h)
        val u = ByteArray(uvRow * h / 2); val v = ByteArray(uvRow * h / 2)
        FramePixels.argbToYuv(argb, w, h, y, yRow, u, v, uvRow, 2)
        val back = IntArray(w * h)
        FramePixels.yuvToArgb(y, yRow, u, v, uvRow, 2, w, h, back, w, h)
        var maxErr = 0
        for (i in argb.indices) for (sh in listOf(16, 8, 0)) maxErr = maxOf(maxErr, abs((argb[i] shr sh and 0xFF) - (back[i] shr sh and 0xFF)))
        assertTrue("max channel error $maxErr", maxErr <= 12)
        val flat = IntArray(w * h) { 0xFF4080C0.toInt() }
        FramePixels.argbToYuv(flat, w, h, y, yRow, u, v, uvRow, 2)
        FramePixels.yuvToArgb(y, yRow, u, v, uvRow, 2, w, h, back, w, h)
        for (p in back) for (sh in listOf(16, 8, 0)) assertTrue(abs((p shr sh and 0xFF) - (flat[0] shr sh and 0xFF)) <= 3)
    }

    @Test fun rotation_metadata_is_applied() {
        val w = 3; val h = 2
        val src = IntArray(6) { it }
        val (r90, w90, h90) = FramePixels.rotate(src, w, h, 90)
        assertEquals(2, w90); assertEquals(3, h90)
        assertArrayEquals(intArrayOf(3, 0, 4, 1, 5, 2), r90)
        var cur = src; var cw = w; var ch = h
        repeat(4) { val r = FramePixels.rotate(cur, cw, ch, 90); cur = r.first; cw = r.second; ch = r.third }
        assertArrayEquals(src, cur)
        assertArrayEquals(intArrayOf(5, 4, 3, 2, 1, 0), FramePixels.rotate(src, w, h, 180).first)
    }

    @Test fun audio_interleave_keeps_sync_and_fps_duration() {
        assertTrue(AvInterleave.shouldWriteAudio(1_050_000, 1_000_000, false))
        assertFalse(AvInterleave.shouldWriteAudio(1_200_000, 1_000_000, false))
        assertTrue(AvInterleave.shouldWriteAudio(9_000_000, 1_000_000, true))
        val pts = (0 until 301).map { it * 33_333L }
        assertEquals(30.0, VideoTimeline.averageFps(pts), 0.01)
        assertFalse(VideoTimeline.isVariable(pts))
        assertEquals(Pair(1080, 1920), VideoTimeline.outputSize(1080, 1920, 4096))
        assertEquals(Pair(720, 1280), VideoTimeline.outputSize(1080, 1920, 1280))
        val (ow, oh) = VideoTimeline.outputSize(1001, 563, 640)
        assertTrue(ow % 2 == 0 && oh % 2 == 0)
    }

    @Test fun gaze_changes_inside_the_eye_are_kept() {
        val proc = VideoFrameProcessor(reference(), VideoShapeSettings())
        val tracker = VideoFaceTracker()
        var t = 0L
        repeat(40) { proc.process(SyntheticHead.image(), n, n, tracker.update(listOf(SyntheticHead.face()), n, n, t), null); t += 33_333 }
        val a = SyntheticHead.image(); proc.process(a, n, n, tracker.update(listOf(SyntheticHead.face(gazeX = 0.3)), n, n, t), null); t += 33_333
        val b = SyntheticHead.image(); proc.process(b, n, n, tracker.update(listOf(SyntheticHead.face(gazeX = -0.3)), n, n, t), null)
        assertFalse("different gaze must give different eyes", a.contentEquals(b))
    }
}
