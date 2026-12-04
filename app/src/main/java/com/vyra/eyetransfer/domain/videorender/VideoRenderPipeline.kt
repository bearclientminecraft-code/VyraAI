package com.vyra.eyetransfer.domain.videorender

import com.vyra.eyetransfer.domain.occlusion.OcclusionDetector
import com.vyra.eyetransfer.domain.occlusion.OcclusionTemporalFilter
import com.vyra.eyetransfer.domain.transfer.PixelRect
import com.vyra.eyetransfer.domain.videotracking.RawFace
import com.vyra.eyetransfer.domain.videotracking.TrackStatus
import com.vyra.eyetransfer.domain.videotracking.TrackerConfig
import com.vyra.eyetransfer.domain.videotracking.VideoFaceTracker
import com.vyra.eyetransfer.domain.videotransfer.VideoFrameProcessor
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** One decoded, upright frame. [argb] may be a reused buffer: consumers must not keep it. */
class DecodedFrame(val ptsUs: Long, val width: Int, val height: Int, val argb: IntArray)

data class VideoStreamInfo(
    /** Size of the frames delivered by the source (upright, after rotation and scaling). */
    val width: Int,
    val height: Int,
    val durationUs: Long,
    val frameRate: Double,
    /** Rotation stored in the source file (already applied to the delivered frames). */
    val rotationDegrees: Int,
    val hasAudio: Boolean
)

interface FrameSource : AutoCloseable {
    val info: VideoStreamInfo
    /** Next frame in presentation order, or null at the end of the stream. */
    fun next(): DecodedFrame?
}

/** Face Landmarker in VIDEO mode (it tracks internally; timestamps must increase). */
interface LandmarkSource : AutoCloseable {
    fun detect(frame: DecodedFrame): List<RawFace>
}

/** Encoder + muxer (+ audio copy). */
interface FrameOutput : AutoCloseable {
    fun write(frame: DecodedFrame)
    /** Finishes the file. Returns false if the file could not be completed. */
    fun finish(): Boolean
    /** Stops, releases everything and deletes the partial file. */
    fun abort()
}

data class VideoRenderStats(
    val framesProcessed: Int = 0,
    val framesTracked: Int = 0,
    val framesHeld: Int = 0,
    val framesLost: Int = 0,
    val framesTransferred: Int = 0,
    val framesOccluded: Int = 0,
    val blinks: Int = 0,
    val reacquisitions: Int = 0,
    val avgFrameMs: Double = 0.0,
    /** Largest |yaw| the pose estimator reported while tracking (an estimate, saturates at 90). */
    val maxEstimatedYawDeg: Double = 0.0,
    /** Largest |yaw| at which at least one eye was actually transferred with weight >= 0.5. */
    val maxTransferredYawDeg: Double = 0.0,
    val firstPtsUs: Long = -1,
    val lastPtsUs: Long = -1
)

data class RenderProgress(val framesDone: Int, val ptsUs: Long, val durationUs: Long) {
    /** Fraction of the timeline processed (real position, not a guessed percentage). */
    val fraction: Double get() = if (durationUs > 0) (ptsUs.toDouble() / durationUs).coerceIn(0.0, 1.0) else 0.0
}

sealed interface RenderOutcome {
    data class Completed(val stats: VideoRenderStats) : RenderOutcome
    data class Cancelled(val stats: VideoRenderStats) : RenderOutcome
    data class Failed(val reason: String, val stats: VideoRenderStats, val cause: Throwable? = null) : RenderOutcome
}

/**
 * Streams the video frame by frame (never the whole video in memory):
 * decode -> landmarks -> tracking (identity, filters, blink, gaze, pose) -> occlusion ->
 * eye transfer ([VideoFrameProcessor]) -> encoder. Frames are processed in order and keep their
 * original timestamps, so duration, variable frame rate and audio sync are preserved.
 * On cancel or error the output is aborted (partial file deleted) and every resource is closed.
 */
class VideoRenderPipeline(
    private val source: FrameSource,
    private val landmarks: LandmarkSource,
    private val occlusion: OcclusionDetector?,
    private val output: FrameOutput,
    private val processor: VideoFrameProcessor,
    trackerConfig: TrackerConfig = TrackerConfig(),
    private val isCancelled: () -> Boolean = { false },
    private val onProgress: (RenderProgress, VideoRenderStats) -> Unit = { _, _ -> },
    private val clockNs: () -> Long = System::nanoTime
) {
    private val tracker = VideoFaceTracker(trackerConfig)
    private val occlusionFilter = OcclusionTemporalFilter()

    fun run(): RenderOutcome {
        var stats = VideoRenderStats()
        var totalNs = 0L
        var finished = false
        try {
            val info = source.info
            var lastPts = Long.MIN_VALUE
            while (true) {
                if (isCancelled()) return RenderOutcome.Cancelled(stats)
                val frame = source.next() ?: break
                if (frame.ptsUs <= lastPts) continue // never feed non-increasing timestamps to tracker/encoder
                lastPts = frame.ptsUs
                val t0 = clockNs()
                val faces = landmarks.detect(frame)
                val track = tracker.update(faces, frame.width, frame.height, frame.ptsUs)
                val region = eyeRegion(track.features, frame.width, frame.height)
                val raw = if (occlusion != null && region != null) occlusion.detect(frame.argb, frame.width, frame.height, region, frame.ptsUs) else null
                val occ = if (occlusion != null) occlusionFilter.update(raw, frame.ptsUs) else null
                val report = processor.process(frame.argb, frame.width, frame.height, track, occ)
                output.write(frame)
                totalNs += clockNs() - t0
                val n = stats.framesProcessed + 1
                val yaw = track.pose?.yawDeg?.let { abs(it) } ?: 0.0
                val tracked = track.status == TrackStatus.TRACKING
                val maxW = max(report.left.weight, report.right.weight)
                stats = stats.copy(
                    framesProcessed = n,
                    framesTracked = stats.framesTracked + if (tracked) 1 else 0,
                    framesHeld = stats.framesHeld + if (track.status == TrackStatus.HOLDING) 1 else 0,
                    framesLost = stats.framesLost + if (track.status == TrackStatus.LOST || track.status == TrackStatus.SEARCHING) 1 else 0,
                    framesTransferred = stats.framesTransferred + if (report.transferred) 1 else 0,
                    framesOccluded = stats.framesOccluded + if (report.occluded) 1 else 0,
                    blinks = tracker.bothEyeBlinks,
                    reacquisitions = tracker.reacquisitions,
                    avgFrameMs = totalNs / 1e6 / n,
                    maxEstimatedYawDeg = if (tracked) max(stats.maxEstimatedYawDeg, yaw) else stats.maxEstimatedYawDeg,
                    maxTransferredYawDeg = if (tracked && report.transferred && maxW >= 0.5) max(stats.maxTransferredYawDeg, yaw) else stats.maxTransferredYawDeg,
                    firstPtsUs = if (stats.firstPtsUs < 0) frame.ptsUs else stats.firstPtsUs,
                    lastPtsUs = frame.ptsUs
                )
                onProgress(RenderProgress(n, frame.ptsUs, info.durationUs), stats)
            }
            if (stats.framesProcessed == 0) return RenderOutcome.Failed("no_frames", stats)
            if (isCancelled()) return RenderOutcome.Cancelled(stats)
            if (!output.finish()) return RenderOutcome.Failed("mux_failed", stats)
            finished = true
            return RenderOutcome.Completed(stats)
        } catch (oom: OutOfMemoryError) {
            return RenderOutcome.Failed("out_of_memory", stats, oom)
        } catch (e: Exception) {
            return RenderOutcome.Failed(e.message ?: e.javaClass.simpleName, stats, e)
        } finally {
            if (!finished) runCatching { output.abort() }
            runCatching { occlusion?.close() }
            runCatching { landmarks.close() }
            runCatching { source.close() }
            runCatching { output.close() }
        }
    }

    companion object {
        /** Area around both eyes (incl. brows) that the occlusion detector has to check. */
        fun eyeRegion(f: com.vyra.eyetransfer.domain.analysis.FaceFeatures?, w: Int, h: Int): PixelRect? {
            if (f == null) return null
            val pts = f.leftEye.outline + f.rightEye.outline + f.leftEyebrow.outline + f.rightEyebrow.outline
            val minX = pts.minOf { it.x } * w; val maxX = pts.maxOf { it.x } * w
            val minY = pts.minOf { it.y } * h; val maxY = pts.maxOf { it.y } * h
            val m = 0.35 * (maxX - minX)
            val l = (minX - m).roundToInt().coerceIn(0, w - 1); val r = (maxX + m).roundToInt().coerceIn(l + 1, w)
            val t = (minY - m).roundToInt().coerceIn(0, h - 1); val b = (maxY + m).roundToInt().coerceIn(t + 1, h)
            return PixelRect(l, t, r, b)
        }
    }
}

/** Audio/video interleaving rule used by the muxer: write audio samples up to the current video time. */
object AvInterleave {
    /** Audio may run this far ahead of the last written video frame. */
    const val AUDIO_LEAD_US = 100_000L
    fun shouldWriteAudio(audioPtsUs: Long, lastVideoPtsUs: Long, videoEnded: Boolean): Boolean =
        videoEnded || audioPtsUs <= lastVideoPtsUs + AUDIO_LEAD_US
}

/** Timeline facts measured from real timestamps (no constant frame interval is assumed). */
object VideoTimeline {
    fun averageFps(pts: List<Long>): Double {
        if (pts.size < 2) return 0.0
        val span = pts.last() - pts.first()
        return if (span > 0) (pts.size - 1) * 1e6 / span else 0.0
    }

    /** True when frame intervals differ by more than 20% (variable frame rate). */
    fun isVariable(pts: List<Long>): Boolean {
        if (pts.size < 3) return false
        val d = pts.zipWithNext { a, b -> b - a }
        val mean = d.average()
        return d.any { abs(it - mean) > 0.2 * mean }
    }

    /** Output size: even dimensions, long side at most [maxLongSide], aspect kept. */
    fun outputSize(w: Int, h: Int, maxLongSide: Int): Pair<Int, Int> {
        val s = min(1.0, maxLongSide.toDouble() / max(w, h))
        fun even(v: Double) = max(2, (v / 2).roundToInt() * 2)
        return Pair(even(w * s), even(h * s))
    }
}
