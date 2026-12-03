package com.vyra.eyetransfer.domain.transfer

import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * ARGB_8888 pixels of a rectangular part of a bitmap ([rect] is in that bitmap's pixel coordinates).
 * Only the region of interest is ever copied out of a bitmap, never the whole image.
 */
class PixelPatch(val rect: PixelRect, val pixels: IntArray) {
    init {
        require(!rect.isEmpty) { "Empty patch" }
        require(pixels.size.toLong() == rect.pixelCount) { "Pixel count does not match the rectangle" }
    }

    /**
     * Bilinear sample at a continuous position in bitmap coordinates (pixel centres at i + 0.5).
     * Writes R, G, B (0..255) into [out]; returns false if the position is outside the patch.
     */
    fun sample(x: Double, y: Double, out: FloatArray): Boolean {
        val fx = x - 0.5 - rect.left
        val fy = y - 0.5 - rect.top
        if (fx < -0.5 || fy < -0.5 || fx > rect.width - 0.5 || fy > rect.height - 0.5) return false
        val w = rect.width
        val h = rect.height
        val x0 = floor(fx).toInt().coerceIn(0, w - 1)
        val y0 = floor(fy).toInt().coerceIn(0, h - 1)
        val x1 = min(x0 + 1, w - 1)
        val y1 = min(y0 + 1, h - 1)
        val ax = (fx - x0).coerceIn(0.0, 1.0).toFloat()
        val ay = (fy - y0).coerceIn(0.0, 1.0).toFloat()
        val p00 = pixels[y0 * w + x0]
        val p10 = pixels[y0 * w + x1]
        val p01 = pixels[y1 * w + x0]
        val p11 = pixels[y1 * w + x1]
        for (c in 0..2) {
            val sh = 16 - 8 * c
            val v00 = (p00 ushr sh and 0xFF).toFloat()
            val v10 = (p10 ushr sh and 0xFF).toFloat()
            val v01 = (p01 ushr sh and 0xFF).toFloat()
            val v11 = (p11 ushr sh and 0xFF).toFloat()
            out[c] = (v00 * (1 - ax) + v10 * ax) * (1 - ay) + (v01 * (1 - ax) + v11 * ax) * ay
        }
        return true
    }
}

/**
 * Renders one eye: backward-warps the Reference eye region into the Target geometry, matches colour,
 * lighting and texture to the Target, and blends it in through the feathered eye mask. Only Target
 * pixels with mask > 0 are written; every other pixel keeps its exact original value.
 * Pure Kotlin, so the whole pipeline runs in JVM unit tests.
 */
object EyeTransferEngine {
    /** Inside the eye opening only part of the colour correction is applied: the iris colour comes from the Reference. */
    const val OPENING_LUMA_CORRECTION = 0.75f
    const val OPENING_CHROMA_CORRECTION = 0.35f
    const val TEXTURE_TOLERANCE = 1.15
    const val MAX_GRAIN = 8.0

    fun render(plan: EyeWarpPlan, target: PixelPatch, reference: PixelPatch, params: TransferParams): EyeRenderReport {
        require(target.rect == plan.targetRoi) { "Target patch must cover the planned region" }
        val rect = target.rect
        val w = rect.width
        val h = rect.height
        val n = w * h
        val alpha = FloatArray(n)
        val inside = FloatArray(n) // 1 inside the eye opening, 0 outside (smooth over ~3 px)
        val ty = FloatArray(n); val tcb = FloatArray(n); val tcr = FloatArray(n)
        val ry = FloatArray(n); val rcb = FloatArray(n); val rcr = FloatArray(n)
        val rgb = FloatArray(3)
        val mask = plan.mask

        for (j in 0 until h) {
            val y = rect.top + j + 0.5
            for (i in 0 until w) {
                val k = j * w + i
                val x = rect.left + i + 0.5
                val sd = mask.signedDistance(x, y)
                val a = mask.alpha(x, y, sd)
                if (a <= 0.0) continue
                val q = plan.field.map(x, y)
                if (!reference.sample(q.x, q.y, rgb)) continue
                alpha[k] = a.toFloat()
                inside[k] = (((-sd) + 1.5) / 3.0).coerceIn(0.0, 1.0).toFloat()
                ColorSpace.toYCbCr(rgb[0], rgb[1], rgb[2], ry, rcb, rcr, k)
                val p = target.pixels[k]
                ColorSpace.toYCbCr((p ushr 16 and 0xFF).toFloat(), (p ushr 8 and 0xFF).toFloat(), (p and 0xFF).toFloat(), ty, tcb, tcr, k)
            }
        }

        // Statistics region: the lid skin around the opening (same positions in both images after the warp).
        val skin = FloatArray(n) { alpha[it] * (1f - inside[it]) }
        val statWeights = if (skin.sum() >= 30f) skin else alpha

        var lumaGain = 1.0
        if (params.matchColor) {
            val sY = Stats.of(ty, ry, statWeights)
            val sCb = Stats.of(tcb, rcb, statWeights)
            val sCr = Stats.of(tcr, rcr, statWeights)
            lumaGain = sY.gain(0.6, 1.6)
            val gCb = sCb.gain(0.6, 1.4)
            val gCr = sCr.gain(0.6, 1.4)
            for (k in 0 until n) {
                if (alpha[k] <= 0f) continue
                val kY = 1f - inside[k] * (1f - OPENING_LUMA_CORRECTION)
                val kC = 1f - inside[k] * (1f - OPENING_CHROMA_CORRECTION)
                ry[k] += (((ry[k] - sY.meanRef) * lumaGain + sY.meanTarget).toFloat() - ry[k]) * kY
                rcb[k] += (((rcb[k] - sCb.meanRef) * gCb + sCb.meanTarget).toFloat() - rcb[k]) * kC
                rcr[k] += (((rcr[k] - sCr.meanRef) * gCr + sCr.meanTarget).toFloat() - rcr[k]) * kC
            }
            // Low-frequency lighting: ratio of locally averaged skin luminance (normalized convolution).
            val radius = max(2, (0.10 * plan.target.width).roundToInt())
            val wT = Blur.weighted(ty, skin, w, h, radius)
            val wR = Blur.weighted(ry, skin, w, h, radius)
            for (k in 0 until n) {
                if (alpha[k] <= 0f || wR[k].isNaN() || wT[k].isNaN() || wR[k] < 1f) continue
                val ratio = (wT[k] / wR[k]).coerceIn(0.8f, 1.25f)
                val kY = 1f - inside[k] * (1f - OPENING_LUMA_CORRECTION)
                ry[k] *= 1f + (ratio - 1f) * kY
            }
        }

        var texture = TextureAction.NONE
        if (params.matchTexture) {
            val bT = Blur.box(ty, w, h, 1)
            val bR = Blur.box(ry, w, h, 1)
            val hfT = Stats.highPassStd(ty, bT, statWeights)
            val hfR = Stats.highPassStd(ry, bR, statWeights)
            if (hfR > hfT * TEXTURE_TOLERANCE && hfR > 0.5) {
                val f = (hfT / hfR).coerceIn(0.4, 1.0).toFloat()
                for (k in 0 until n) if (alpha[k] > 0f) ry[k] = bR[k] + (ry[k] - bR[k]) * f
                texture = TextureAction.SOFTENED
            } else if (hfT > hfR * TEXTURE_TOLERANCE && hfT > 0.5) {
                val sigma = min(MAX_GRAIN, sqrt(hfT * hfT - hfR * hfR)).toFloat()
                val rnd = java.util.Random(31L * rect.left + 17L * rect.top + rect.width)
                for (k in 0 until n) if (alpha[k] > 0f) ry[k] += (rnd.nextGaussian().toFloat() * sigma)
                texture = TextureAction.GRAIN_ADDED
            }
        }

        var changed = 0
        val s = params.strength
        for (k in 0 until n) {
            val a = alpha[k] * s
            if (a <= 0f) continue
            val y = ty[k] + (ry[k] - ty[k]) * a
            val cb = tcb[k] + (rcb[k] - tcb[k]) * a
            val cr = tcr[k] + (rcr[k] - tcr[k]) * a
            val old = target.pixels[k]
            val nv = (old and 0xFF000000.toInt()) or ColorSpace.toRgb(y, cb, cr)
            if (nv != old) changed++
            target.pixels[k] = nv
        }

        return EyeRenderReport(
            side = plan.side,
            model = plan.model,
            changedPixels = changed,
            scale = 1.0 / plan.cornerSimilarity.inverse().scale,
            rotationDegrees = Math.toDegrees(plan.cornerSimilarity.rotationRadians),
            lumaGain = lumaGain,
            textureAction = texture
        )
    }
}

/** Full-range BT.601 YCbCr. */
internal object ColorSpace {
    fun toYCbCr(r: Float, g: Float, b: Float, y: FloatArray, cb: FloatArray, cr: FloatArray, k: Int) {
        y[k] = 0.299f * r + 0.587f * g + 0.114f * b
        cb[k] = -0.168736f * r - 0.331264f * g + 0.5f * b
        cr[k] = 0.5f * r - 0.418688f * g - 0.081312f * b
    }

    fun toRgb(y: Float, cb: Float, cr: Float): Int {
        val r = (y + 1.402f * cr).roundToInt().coerceIn(0, 255)
        val g = (y - 0.344136f * cb - 0.714136f * cr).roundToInt().coerceIn(0, 255)
        val b = (y + 1.772f * cb).roundToInt().coerceIn(0, 255)
        return (r shl 16) or (g shl 8) or b
    }
}

/** Weighted mean / standard deviation of the Target and the warped Reference over the same pixels. */
internal class Stats(val meanTarget: Double, val stdTarget: Double, val meanRef: Double, val stdRef: Double) {
    fun gain(lo: Double, hi: Double): Double =
        if (stdRef > 0.5 && stdTarget > 0.0) (stdTarget / stdRef).coerceIn(lo, hi) else 1.0

    companion object {
        fun of(target: FloatArray, ref: FloatArray, weights: FloatArray): Stats {
            var sw = 0.0; var st = 0.0; var sr = 0.0
            for (k in weights.indices) {
                val wt = weights[k].toDouble()
                if (wt <= 0.0) continue
                sw += wt; st += wt * target[k]; sr += wt * ref[k]
            }
            if (sw <= 0.0) return Stats(0.0, 0.0, 0.0, 0.0)
            val mt = st / sw
            val mr = sr / sw
            var vt = 0.0; var vr = 0.0
            for (k in weights.indices) {
                val wt = weights[k].toDouble()
                if (wt <= 0.0) continue
                vt += wt * (target[k] - mt) * (target[k] - mt)
                vr += wt * (ref[k] - mr) * (ref[k] - mr)
            }
            return Stats(mt, sqrt(vt / sw), mr, sqrt(vr / sw))
        }

        fun highPassStd(v: FloatArray, blurred: FloatArray, weights: FloatArray): Double {
            var sw = 0.0; var s2 = 0.0
            for (k in weights.indices) {
                val wt = weights[k].toDouble()
                if (wt <= 0.0) continue
                val d = (v[k] - blurred[k]).toDouble()
                sw += wt; s2 += wt * d * d
            }
            return if (sw > 0.0) sqrt(s2 / sw) else 0.0
        }
    }
}

/** Separable box blurs on a w x h float plane (edges clamped). */
internal object Blur {
    fun box(src: FloatArray, w: Int, h: Int, radius: Int): FloatArray {
        val tmp = FloatArray(src.size)
        val out = FloatArray(src.size)
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                var s = 0f
                for (d in -radius..radius) s += src[row + (x + d).coerceIn(0, w - 1)]
                tmp[row + x] = s / (2 * radius + 1)
            }
        }
        for (x in 0 until w) for (y in 0 until h) {
            var s = 0f
            for (d in -radius..radius) s += tmp[(y + d).coerceIn(0, h - 1) * w + x]
            out[y * w + x] = s / (2 * radius + 1)
        }
        return out
    }

    /** Running-sum box blur (O(1) per pixel for any radius), zero outside the plane. */
    private fun boxSum(src: FloatArray, w: Int, h: Int, r: Int): FloatArray {
        val tmp = FloatArray(src.size)
        for (y in 0 until h) {
            val row = y * w
            var s = 0.0
            for (x in 0..min(r, w - 1)) s += src[row + x]
            for (x in 0 until w) {
                tmp[row + x] = s.toFloat()
                val add = x + r + 1
                val rem = x - r
                if (add < w) s += src[row + add]
                if (rem >= 0) s -= src[row + rem]
            }
        }
        val out = FloatArray(src.size)
        for (x in 0 until w) {
            var s = 0.0
            for (y in 0..min(r, h - 1)) s += tmp[y * w + x]
            for (y in 0 until h) {
                out[y * w + x] = s.toFloat()
                val add = y + r + 1
                val rem = y - r
                if (add < h) s += tmp[add * w + x]
                if (rem >= 0) s -= tmp[rem * w + x]
            }
        }
        return out
    }

    /** Normalized convolution: blur(v * weight) / blur(weight); NaN where no weight is nearby. */
    fun weighted(v: FloatArray, weight: FloatArray, w: Int, h: Int, radius: Int): FloatArray {
        val vw = FloatArray(v.size) { v[it] * weight[it] }
        var a = boxSum(vw, w, h, radius)
        var b = boxSum(weight, w, h, radius)
        // Second pass makes the kernel a smooth tent instead of a box.
        a = boxSum(a, w, h, radius)
        b = boxSum(b, w, h, radius)
        return FloatArray(v.size) { if (b[it] > 1e-3f) a[it] / b[it] else Float.NaN }
    }
}
