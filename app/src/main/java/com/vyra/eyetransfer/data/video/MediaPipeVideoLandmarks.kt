package com.vyra.eyetransfer.data.video

import android.content.Context
import android.graphics.Bitmap
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.facelandmarker.FaceLandmarker
import com.vyra.eyetransfer.domain.analysis.PointF2
import com.vyra.eyetransfer.domain.videorender.DecodedFrame
import com.vyra.eyetransfer.domain.videorender.LandmarkSource
import com.vyra.eyetransfer.domain.videotracking.RawFace
import kotlin.math.max
import kotlin.math.roundToInt

/** Tracking Quality: long side of the image given to the landmark model. */
enum class TrackingQuality(val maxSide: Int) { FAST(480), BALANCED(720), HIGH(1080) }

/**
 * Downscales an ARGB frame (nearest) into a reused bitmap. Landmarks are normalized, so the
 * detection size does not change the coordinates used on the full frame.
 */
class FrameBitmapScaler(private val maxSide: Int) {
    private var bitmap: Bitmap? = null
    private var buf = IntArray(0)

    fun scale(argb: IntArray, w: Int, h: Int): Bitmap {
        val s = minOf(1.0, maxSide.toDouble() / max(w, h))
        val dw = max(1, (w * s).roundToInt()); val dh = max(1, (h * s).roundToInt())
        val bm = bitmap?.takeIf { it.width == dw && it.height == dh } ?: Bitmap.createBitmap(dw, dh, Bitmap.Config.ARGB_8888).also { bitmap?.recycle(); bitmap = it }
        if (dw == w && dh == h) { bm.setPixels(argb, 0, w, 0, 0, w, h); return bm }
        if (buf.size != dw * dh) buf = IntArray(dw * dh)
        for (j in 0 until dh) { val sy = j * h / dh * w; for (i in 0 until dw) buf[j * dw + i] = argb[sy + i * w / dw] }
        bm.setPixels(buf, 0, dw, 0, 0, dw, dh)
        return bm
    }

    fun release() { bitmap?.recycle(); bitmap = null }
}

/** MediaPipe timestamps are milliseconds and must strictly increase. */
class MonotonicMs {
    private var last = -1L
    fun of(ptsUs: Long): Long { val ms = max(ptsUs / 1000, last + 1); last = ms; return ms }
}

/**
 * Face Landmarker in VIDEO mode: MediaPipe runs the full face detector only when its own
 * frame-to-frame tracking is lost and otherwise refines landmarks from the previous frame.
 * Up to [MAX_FACES] faces are returned; the tracker picks the target person among them.
 */
class MediaPipeVideoLandmarks(context: Context, quality: TrackingQuality) : LandmarkSource {
    private val scaler = FrameBitmapScaler(quality.maxSide)
    private val clock = MonotonicMs()
    private val landmarker: FaceLandmarker = FaceLandmarker.createFromOptions(
        context.applicationContext,
        FaceLandmarker.FaceLandmarkerOptions.builder()
            .setBaseOptions(BaseOptions.builder().setModelAssetPath(MODEL_ASSET).build())
            .setRunningMode(RunningMode.VIDEO)
            .setNumFaces(MAX_FACES)
            .setMinFaceDetectionConfidence(0.5f)
            .setMinFacePresenceConfidence(0.5f)
            .setMinTrackingConfidence(0.5f)
            .setOutputFaceBlendshapes(false)
            .build()
    )

    override fun detect(frame: DecodedFrame): List<RawFace> {
        val bm = scaler.scale(frame.argb, frame.width, frame.height)
        val result = landmarker.detectForVideo(BitmapImageBuilder(bm).build(), clock.of(frame.ptsUs))
        // MediaPipe z is in units of the (detection) image width; the tracker expects frame width units,
        // which are the same after normalization because the aspect ratio is kept.
        return result.faceLandmarks().map { face -> RawFace(face.map { PointF2(it.x(), it.y()) }, face.map { it.z() }) }
    }

    override fun close() {
        runCatching { landmarker.close() }
        scaler.release()
    }

    companion object {
        const val MODEL_ASSET = "face_landmarker.task"
        const val MAX_FACES = 3
    }
}
