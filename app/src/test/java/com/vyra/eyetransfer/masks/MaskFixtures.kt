package com.vyra.eyetransfer.masks

import com.vyra.eyetransfer.analysis.SyntheticFace
import com.vyra.eyetransfer.analysis.SyntheticFace.EyeSpec
import com.vyra.eyetransfer.core.masks.LumaSampler
import com.vyra.eyetransfer.core.masks.MaskBuilder
import com.vyra.eyetransfer.domain.analysis.AnalysisResult
import com.vyra.eyetransfer.domain.analysis.FaceFeatureExtractor
import com.vyra.eyetransfer.domain.analysis.FaceFeatures
import com.vyra.eyetransfer.domain.analysis.PointF2
import com.vyra.eyetransfer.domain.masks.AlphaLayer
import com.vyra.eyetransfer.domain.masks.MaskBuildResult
import com.vyra.eyetransfer.domain.masks.MaskSet
import kotlin.math.hypot

/**
 * TEST INPUT ONLY. Landmarks come from the existing SyntheticFace helper and go through the real
 * FaceFeatureExtractor, so the tests exercise the same chain as the app (landmarks -> features -> masks).
 * They check how geometry is processed; they say nothing about how well the detector finds real faces.
 */
object MaskFixtures {
    const val W = 2000
    const val H = 1500

    val rightEyeSpec = EyeSpec(0.35f, 0.40f, 150f, 45f, 55f)
    val leftEyeSpec = EyeSpec(0.65f, 0.40f, 150f, 45f, 55f)

    fun landmarks(
        w: Int = W, h: Int = H, right: EyeSpec = rightEyeSpec, left: EyeSpec = leftEyeSpec
    ): List<PointF2> = SyntheticFace.build(w, h, right, left)

    fun features(
        landmarks: List<PointF2> = landmarks(), w: Int = W, h: Int = H
    ): FaceFeatures = ((FaceFeatureExtractor.extract(listOf(landmarks), w, h)) as AnalysisResult.Success).features

    fun masks(f: FaceFeatures = features(), sampler: LumaSampler? = null): MaskSet =
        (MaskBuilder.build(f, sampler) as MaskBuildResult.Success).masks

    /** Coverage of [layer] at pixel (x, y); 0 outside its rectangle. */
    fun alpha(layer: AlphaLayer?, x: Int, y: Int): Int {
        if (layer == null) return 0
        val r = layer.rect
        if (x < r.left || x >= r.right || y < r.top || y >= r.bottom) return 0
        return layer.data[(y - r.top) * r.width + (x - r.left)].toInt() and 0xFF
    }

    fun sum(layer: AlphaLayer?): Double = layer?.data?.sumOf { (it.toInt() and 0xFF).toDouble() }?.div(255.0) ?: 0.0

    /** Synthetic eye picture: dark pupil, mid iris, bright sclera and one corneal highlight. */
    fun eyeSampler(cx: Float, cy: Float, irisR: Float, pupilR: Float) = LumaSampler { x, y ->
        val d = hypot(x - cx, y - cy)
        when {
            hypot(x - (cx - pupilR * 0.3f), y - (cy - pupilR * 0.3f)) < pupilR * 0.25f -> 250f
            d < pupilR -> 20f
            d < irisR -> 110f
            else -> 200f
        }
    }
}
