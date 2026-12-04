package com.vyra.eyetransfer.data.video

import android.graphics.Bitmap
import android.content.Context
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.framework.image.ByteBufferExtractor
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarker
import com.google.mediapipe.tasks.vision.imagesegmenter.ImageSegmenter
import com.vyra.eyetransfer.domain.occlusion.OcclusionDetector
import com.vyra.eyetransfer.domain.occlusion.OcclusionMask
import com.vyra.eyetransfer.domain.transfer.PixelRect
import java.nio.ByteOrder
import kotlin.math.hypot
import kotlin.math.max

/**
 * Real occlusion detection with two MediaPipe models:
 * 1. Selfie multiclass segmenter on a crop around the eyes: per-pixel probabilities of
 *    background / hair / body skin / face skin / clothes / other. Hands and arms are "body skin",
 *    sleeves "clothes" -> occluder; "face skin" tells real face pixels apart.
 * 2. Hand Landmarker (VIDEO mode) on the whole frame: 21 points per hand; their hull (slightly
 *    widened) marks the hand even where the segmenter is unsure (fingers, motion blur).
 * Both are combined by [OcclusionMask.combine] on a [GRID]x[GRID] grid over the eye region.
 */
class MediaPipeOcclusionDetector(context: Context, models: VisionModels) : OcclusionDetector {
    private val segmenter: ImageSegmenter = ImageSegmenter.createFromOptions(
        context.applicationContext,
        ImageSegmenter.ImageSegmenterOptions.builder()
            .setBaseOptions(BaseOptions.builder().setModelAssetBuffer(models.map(VisionModels.Model.SEGMENTER)).build())
            .setRunningMode(RunningMode.IMAGE)
            .setOutputConfidenceMasks(true)
            .setOutputCategoryMask(false)
            .build()
    )
    private val hands: HandLandmarker = HandLandmarker.createFromOptions(
        context.applicationContext,
        HandLandmarker.HandLandmarkerOptions.builder()
            .setBaseOptions(BaseOptions.builder().setModelAssetBuffer(models.map(VisionModels.Model.HANDS)).build())
            .setRunningMode(RunningMode.VIDEO)
            .setNumHands(2)
            .setMinHandDetectionConfidence(0.4f)
            .setMinHandPresenceConfidence(0.4f)
            .setMinTrackingConfidence(0.4f)
            .build()
    )
    private val handScaler = FrameBitmapScaler(480)
    private val clock = MonotonicMs()
    private var crop: Bitmap? = null
    private var cropPx = IntArray(SEG * SEG)

    override fun detect(argb: IntArray, width: Int, height: Int, region: PixelRect, timeUs: Long): OcclusionMask? {
        // --- hands on the whole frame
        val hb = handScaler.scale(argb, width, height)
        val handResult = hands.detectForVideo(BitmapImageBuilder(hb).build(), clock.of(timeUs))
        val hulls = handResult.landmarks().map { hand -> hull(hand.map { doubleArrayOf(it.x() * width.toDouble(), it.y() * height.toDouble()) }) }

        // --- segmentation on the eye region (resampled to the model's 256x256 input)
        val rw = region.width; val rh = region.height
        for (j in 0 until SEG) { val sy = region.top + j * rh / SEG; for (i in 0 until SEG) cropPx[j * SEG + i] = argb[sy * width + region.left + i * rw / SEG] }
        val bm = crop ?: Bitmap.createBitmap(SEG, SEG, Bitmap.Config.ARGB_8888).also { crop = it }
        bm.setPixels(cropPx, 0, SEG, 0, 0, SEG, SEG)
        val seg = segmenter.segment(BitmapImageBuilder(bm).build())
        val masks = seg.confidenceMasks().orElse(null)
        fun floats(k: Int): FloatArray? = masks?.getOrNull(k)?.let { mp ->
            val b = ByteBufferExtractor.extract(mp).order(ByteOrder.nativeOrder()).asFloatBuffer()
            FloatArray(b.remaining()).also { b.get(it) }
        }
        val body = floats(BODY_SKIN); val clothes = floats(CLOTHES); val face = floats(FACE_SKIN)
        val mw = masks?.getOrNull(0)?.width ?: SEG; val mh = masks?.getOrNull(0)?.height ?: SEG

        val values = FloatArray(GRID * GRID)
        var any = false
        for (gy in 0 until GRID) for (gx in 0 until GRID) {
            val x = region.left + (gx + 0.5) / GRID * rw
            val y = region.top + (gy + 0.5) / GRID * rh
            val mi = ((gy + 0.5) / GRID * mh).toInt().coerceIn(0, mh - 1) * mw + ((gx + 0.5) / GRID * mw).toInt().coerceIn(0, mw - 1)
            val occ = (body?.getOrNull(mi) ?: 0f) + (clothes?.getOrNull(mi) ?: 0f)
            val f = face?.getOrNull(mi) ?: 0f
            val inHand = hulls.maxOfOrNull { insideWidened(it, x, y) } ?: 0f
            val v = OcclusionMask.combine(occ, f, inHand)
            values[gy * GRID + gx] = if (v < NOISE) 0f else v
            if (v >= NOISE) any = true
        }
        masks?.forEach { runCatching { it.close() } }
        return if (any) OcclusionMask(region, GRID, GRID, values) else null
    }

    /** Convex hull (monotone chain) of the hand points. */
    private fun hull(p: List<DoubleArray>): List<DoubleArray> {
        val s = p.sortedWith(compareBy({ it[0] }, { it[1] }))
        if (s.size < 3) return s
        fun cross(o: DoubleArray, a: DoubleArray, b: DoubleArray) = (a[0] - o[0]) * (b[1] - o[1]) - (a[1] - o[1]) * (b[0] - o[0])
        val lower = ArrayList<DoubleArray>(); for (q in s) { while (lower.size >= 2 && cross(lower[lower.size - 2], lower.last(), q) <= 0) lower.removeAt(lower.size - 1); lower += q }
        val upper = ArrayList<DoubleArray>(); for (q in s.reversed()) { while (upper.size >= 2 && cross(upper[upper.size - 2], upper.last(), q) <= 0) upper.removeAt(upper.size - 1); upper += q }
        return lower.dropLast(1) + upper.dropLast(1)
    }

    /** 1 inside the hull, fading to 0 at a margin of 12% of the hand size outside it. */
    private fun insideWidened(h: List<DoubleArray>, x: Double, y: Double): Float {
        if (h.size < 3) return 0f
        val size = max(h.maxOf { it[0] } - h.minOf { it[0] }, h.maxOf { it[1] } - h.minOf { it[1] })
        val margin = 0.12 * size
        var inside = true; var best = Double.MAX_VALUE
        for (i in h.indices) {
            val a = h[i]; val b = h[(i + 1) % h.size]
            val ex = b[0] - a[0]; val ey = b[1] - a[1]
            if (ex * (y - a[1]) - ey * (x - a[0]) < 0) inside = false
            val len2 = ex * ex + ey * ey
            val t = if (len2 > 0) (((x - a[0]) * ex + (y - a[1]) * ey) / len2).coerceIn(0.0, 1.0) else 0.0
            best = minOf(best, hypot(x - (a[0] + t * ex), y - (a[1] + t * ey)))
        }
        return if (inside) 1f else (1.0 - best / margin).coerceIn(0.0, 1.0).toFloat()
    }

    override fun close() {
        runCatching { segmenter.close() }
        runCatching { hands.close() }
        handScaler.release()
        crop?.recycle(); crop = null
    }

    companion object {
        const val SEG = 256
        const val GRID = 64
        const val NOISE = 0.15f
        const val BODY_SKIN = 2
        const val FACE_SKIN = 3
        const val CLOTHES = 4
    }
}
