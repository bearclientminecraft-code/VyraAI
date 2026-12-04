package com.vyra.eyetransfer.data.video

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.media.MediaMetadataRetriever
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.facelandmarker.FaceLandmarker
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarker
import com.vyra.eyetransfer.domain.analysis.AnalysisResult
import com.vyra.eyetransfer.domain.analysis.EyeSide
import com.vyra.eyetransfer.domain.analysis.FaceFeatureExtractor
import com.vyra.eyetransfer.domain.analysis.PointF2
import com.vyra.eyetransfer.domain.appearance.AppearanceSettings
import com.vyra.eyetransfer.domain.appearance.ReferenceAppearance
import com.vyra.eyetransfer.domain.videorender.RenderOutcome
import com.vyra.eyetransfer.domain.videorender.RenderProgress
import com.vyra.eyetransfer.domain.videorender.VideoRenderPipeline
import com.vyra.eyetransfer.domain.videorender.VideoRenderStats
import com.vyra.eyetransfer.domain.videorender.VideoTimeline
import com.vyra.eyetransfer.domain.videotracking.HeadRotation
import com.vyra.eyetransfer.domain.videotracking.TrackerConfig
import com.vyra.eyetransfer.domain.videotransfer.ReferenceEyeProfile
import com.vyra.eyetransfer.domain.videotransfer.VideoFrameProcessor
import com.vyra.eyetransfer.domain.videotransfer.VideoShapeSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max

/** Processing Quality: long side of the rendered video. ORIGINAL keeps the source size if the encoder allows. */
enum class ProcessingQuality(val maxLongSide: Int) { PREVIEW(640), BALANCED(1280), HIGH(1920), ORIGINAL(8192) }

data class VideoRenderConfig(
    val shape: VideoShapeSettings,
    val quality: ProcessingQuality,
    val tracking: TrackingQuality,
    val occlusion: Boolean,
    /** 0..1 */
    val smoothing: Double,
    /** Reference eye + eyebrow appearance (built once from the Reference photo); null = shape only. */
    val appearance: ReferenceAppearance? = null,
    val appearanceSettings: AppearanceSettings = AppearanceSettings()
)

sealed interface VideoRenderResult {
    data class Completed(val file: File, val width: Int, val height: Int, val stats: VideoRenderStats, val occlusionUsed: Boolean, val downscaledForMemory: Boolean) : VideoRenderResult
    data class Cancelled(val stats: VideoRenderStats) : VideoRenderResult
    data class Failed(val reason: String, val stats: VideoRenderStats?) : VideoRenderResult
}

/** Pre-render check of the Target video (sampled frames, real detections). */
data class VideoSuitability(
    val probe: VideoProbe,
    val sampledFrames: Int,
    val framesWithFace: Int,
    val framesEyesVisible: Int,
    val framesMultipleFaces: Int,
    /** -1 when the hand model is not downloaded (not checked). */
    val framesHandsNearEyes: Int,
    val maxAbsYawDeg: Double,
    val audioSupported: Boolean,
    val memoryOk: Boolean,
    val resolutionOk: Boolean
) {
    val faceRate: Double get() = if (sampledFrames > 0) framesWithFace.toDouble() / sampledFrames else 0.0
    val verdict: Verdict get() = when {
        sampledFrames == 0 || framesWithFace == 0 -> Verdict.UNSUITABLE
        faceRate < 0.6 || framesEyesVisible < framesWithFace * 0.6 || !audioSupported || !resolutionOk -> Verdict.LIMITED
        else -> Verdict.GOOD
    }
    enum class Verdict { GOOD, LIMITED, UNSUITABLE }
}

/**
 * Android side of Video Eye Transfer: wires MediaCodec decoding/encoding, MediaPipe tracking and
 * occlusion models into the pure [VideoRenderPipeline]. Preview and export use the SAME pipeline and
 * geometry; the preview only renders at a smaller size.
 */
class VideoTransferEngine(private val context: Context) {
    val models = VisionModels(context)
    private val workDir = File(context.filesDir, "video_results")

    fun previewFile() = File(context.cacheDir, "video_preview/preview.mp4")

    suspend fun render(
        videoPath: String,
        reference: ReferenceEyeProfile,
        config: VideoRenderConfig,
        out: File,
        isCancelled: () -> Boolean,
        onProgress: (RenderProgress, VideoRenderStats) -> Unit
    ): VideoRenderResult = withContext(Dispatchers.Default) {
        val probe = try { VideoProbe.read(videoPath) } catch (e: Exception) { return@withContext VideoRenderResult.Failed("unreadable", null) }
        if (probe.audioMime != null && !MediaCodecFrameOutput.muxable(probe.audioMime)) {
            return@withContext VideoRenderResult.Failed("audio_unsupported", null)
        }
        var maxSide = config.quality.maxLongSide
        var downscaled = false
        repeat(2) { attempt ->
            val (tw, th) = VideoTimeline.outputSize(probe.displayWidth, probe.displayHeight, maxSide)
            val (w0, h0) = AvcEncoderSupport.fit(tw, th)
            // Memory: ~6 full-frame ARGB/YUV buffers are alive at once.
            val rt = Runtime.getRuntime()
            val free = rt.maxMemory() - (rt.totalMemory() - rt.freeMemory())
            var w = w0; var h = h0
            while (w.toLong() * h * 4 * 6 > free * 0.6 && max(w, h) > 480) {
                val s = VideoTimeline.outputSize(w, h, (max(w, h) * 0.75).toInt()); w = s.first; h = s.second; downscaled = true
            }
            val tmp = File(out.parentFile, out.name + ".part")
            tmp.delete()
            val occlusion = if (config.occlusion && models.allAvailable) runCatching { MediaPipeOcclusionDetector(context, models) }.getOrNull() else null
            val result = try {
                val source = MediaCodecFrameSource(videoPath, probe, w, h)
                val output = try {
                    MediaCodecFrameOutput(tmp, w, h, probe.frameRate,
                        MediaCodecFrameOutput.bitRateFor(probe.bitRate, probe.displayWidth, probe.displayHeight, w, h, probe.frameRate),
                        if (probe.audioMime != null) videoPath else null)
                } catch (e: Throwable) { source.close(); throw e }
                val landmarks = try { MediaPipeVideoLandmarks(context, config.tracking) } catch (e: Throwable) { source.close(); output.abort(); throw e }
                VideoRenderPipeline(
                    source, landmarks, occlusion, output,
                    VideoFrameProcessor(reference, config.shape, config.appearance, config.appearanceSettings),
                    TrackerConfig(smoothing = config.smoothing), isCancelled, onProgress
                ).run()
            } catch (e: UnsupportedAudioException) {
                occlusion?.close(); tmp.delete()
                return@withContext VideoRenderResult.Failed("audio_unsupported", null)
            } catch (e: OutOfMemoryError) {
                occlusion?.close(); tmp.delete(); RenderOutcome.Failed("out_of_memory", VideoRenderStats())
            } catch (e: Exception) {
                occlusion?.close(); tmp.delete()
                return@withContext VideoRenderResult.Failed(e.message ?: "codec_error", null)
            }
            when (result) {
                is RenderOutcome.Completed -> {
                    out.delete()
                    if (!tmp.renameTo(out)) { tmp.delete(); return@withContext VideoRenderResult.Failed("save_failed", result.stats) }
                    return@withContext VideoRenderResult.Completed(out, w, h, result.stats, occlusion != null, downscaled)
                }
                is RenderOutcome.Cancelled -> { tmp.delete(); return@withContext VideoRenderResult.Cancelled(result.stats) }
                is RenderOutcome.Failed -> {
                    tmp.delete()
                    if (result.reason == "out_of_memory" && attempt == 0 && maxSide > 720) {
                        maxSide = 720; downscaled = true
                    } else return@withContext VideoRenderResult.Failed(result.reason, result.stats)
                }
            }
        }
        VideoRenderResult.Failed("out_of_memory", null)
    }

    fun exportFile(): File = File(workDir, "VYRA_video_${System.currentTimeMillis()}.mp4")

    /** Copies a finished MP4 into Movies/VYRA (MediaStore on Android 10+). */
    suspend fun saveToGallery(file: File): Uri = withContext(Dispatchers.IO) {
        if (!file.isFile || file.length() <= 0L) throw IOException("Result file is missing")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, file.name)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/VYRA")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)
                ?: throw IOException("MediaStore insert failed")
            try {
                (resolver.openOutputStream(uri) ?: throw IOException("no output")).use { o -> file.inputStream().use { it.copyTo(o) } }
                values.clear(); values.put(MediaStore.Video.Media.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
                uri
            } catch (t: Throwable) { runCatching { resolver.delete(uri, null, null) }; throw t }
        } else {
            @Suppress("DEPRECATION")
            val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES), "VYRA")
            if (!dir.isDirectory && !dir.mkdirs()) throw IOException("Cannot create the gallery folder")
            val dst = File(dir, file.name)
            file.inputStream().use { i -> dst.outputStream().use { i.copyTo(it) } }
            MediaScannerConnection.scanFile(context, arrayOf(dst.absolutePath), arrayOf("video/mp4"), null)
            Uri.fromFile(dst)
        }
    }

    /** Samples up to [samples] frames and runs the real detectors on them. */
    suspend fun checkSuitability(videoPath: String, samples: Int = 16, onProgress: (Int, Int) -> Unit): VideoSuitability = withContext(Dispatchers.Default) {
        val probe = VideoProbe.read(videoPath)
        val mmr = MediaMetadataRetriever()
        val face = FaceLandmarker.createFromOptions(context.applicationContext, FaceLandmarker.FaceLandmarkerOptions.builder()
            .setBaseOptions(BaseOptions.builder().setModelAssetPath(MediaPipeVideoLandmarks.MODEL_ASSET).build())
            .setRunningMode(RunningMode.IMAGE).setNumFaces(3).build())
        val hands = if (models.isAvailable(VisionModels.Model.HANDS)) runCatching {
            HandLandmarker.createFromOptions(context.applicationContext, HandLandmarker.HandLandmarkerOptions.builder()
                .setBaseOptions(BaseOptions.builder().setModelAssetBuffer(models.map(VisionModels.Model.HANDS)).build())
                .setRunningMode(RunningMode.IMAGE).setNumHands(2).build())
        }.getOrNull() else null
        var sampled = 0; var withFace = 0; var eyes = 0; var multi = 0; var handsNear = 0; var maxYaw = 0.0
        try {
            mmr.setDataSource(videoPath)
            val dur = max(1L, probe.durationUs)
            for (k in 0 until samples) {
                onProgress(k, samples)
                val t = dur * (2 * k + 1) / (2 * samples)
                var bm = mmr.getFrameAtTime(t, MediaMetadataRetriever.OPTION_CLOSEST_SYNC) ?: continue
                bm = upright(scaleDown(bm, 640), probe)
                sampled++
                val r = face.detect(BitmapImageBuilder(bm).build())
                val faces = r.faceLandmarks()
                if (faces.isNotEmpty()) {
                    withFace++
                    if (faces.size > 1) multi++
                    val pts = faces[0].map { PointF2(it.x(), it.y()) }
                    val z = faces[0].map { it.z() }
                    val pose = FaceFeatureExtractor.headPose(pts, z, bm.width, bm.height)
                    val yaw = pose?.yawDeg ?: 0.0
                    maxYaw = max(maxYaw, abs(yaw))
                    val ex = FaceFeatureExtractor.extract(listOf(pts), bm.width, bm.height)
                    if (ex is AnalysisResult.Success) {
                        val vis = EyeSide.values().maxOf { s ->
                            val e = if (s == EyeSide.LEFT) ex.features.leftEye else ex.features.rightEye
                            val w = hypot(((e.outerCorner.x - e.innerCorner.x) * bm.width).toDouble(), ((e.outerCorner.y - e.innerCorner.y) * bm.height).toDouble())
                            HeadRotation.eyeVisibility(s, yaw, kotlin.math.cos(Math.toRadians(yaw)), w, pts, bm.width, bm.height)
                        }
                        if (vis > 0.5) eyes++
                        if (hands != null) {
                            val eb = ex.features.leftEye.outline + ex.features.rightEye.outline
                            val ey0 = eb.minOf { it.y } - 0.1f; val ey1 = eb.maxOf { it.y } + 0.1f
                            val ex0 = eb.minOf { it.x } - 0.1f; val ex1 = eb.maxOf { it.x } + 0.1f
                            val hr = hands.detect(BitmapImageBuilder(bm).build())
                            if (hr.landmarks().any { h -> h.any { it.x() in ex0..ex1 && it.y() in ey0..ey1 } }) handsNear++
                        }
                    }
                }
                bm.recycle()
            }
        } finally {
            runCatching { mmr.release() }; runCatching { face.close() }; runCatching { hands?.close() }
        }
        val rt = Runtime.getRuntime()
        val need = probe.displayWidth.toLong() * probe.displayHeight * 4 * 6
        VideoSuitability(
            probe, sampled, withFace, eyes, multi, if (hands != null) handsNear else -1, maxYaw,
            probe.audioMime == null || MediaCodecFrameOutput.muxable(probe.audioMime),
            need < rt.maxMemory() * 0.6,
            minOf(probe.displayWidth, probe.displayHeight) >= 240
        )
    }

    private fun scaleDown(b: Bitmap, maxSide: Int): Bitmap {
        val s = maxSide.toFloat() / max(b.width, b.height)
        if (s >= 1f) return b
        val r = Bitmap.createScaledBitmap(b, (b.width * s).toInt().coerceAtLeast(1), (b.height * s).toInt().coerceAtLeast(1), true)
        if (r !== b) b.recycle()
        return r
    }

    /** Some devices return frames without the stored rotation applied; fix that by the aspect ratio. */
    private fun upright(b: Bitmap, p: VideoProbe): Bitmap {
        val wantLandscape = p.displayWidth > p.displayHeight
        if ((b.width > b.height) == wantLandscape || p.rotationDegrees % 180 == 0) return b
        val r = Bitmap.createBitmap(b, 0, 0, b.width, b.height, Matrix().apply { postRotate(p.rotationDegrees.toFloat()) }, true)
        if (r !== b) b.recycle()
        return r
    }
}
