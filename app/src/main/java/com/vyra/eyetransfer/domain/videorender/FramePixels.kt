package com.vyra.eyetransfer.domain.videorender

/**
 * Pixel format conversion and rotation for the video pipeline (pure Kotlin, unit tested).
 * YUV uses BT.601 limited range, the format H.264 encoders/decoders on Android use by default.
 */
object FramePixels {
    /**
     * YUV 4:2:0 (any plane layout: I420, NV12, NV21 described by strides) -> ARGB, with nearest
     * scaling from [srcW]x[srcH] to [dstW]x[dstH] (equal sizes = no scaling).
     */
    fun yuvToArgb(
        y: ByteArray, yRowStride: Int,
        u: ByteArray, v: ByteArray, uvRowStride: Int, uvPixelStride: Int,
        srcW: Int, srcH: Int, out: IntArray, dstW: Int, dstH: Int
    ) {
        for (j in 0 until dstH) {
            val sy = if (dstH == srcH) j else (j * srcH / dstH)
            val yRow = sy * yRowStride
            val uvRow = (sy shr 1) * uvRowStride
            for (i in 0 until dstW) {
                val sx = if (dstW == srcW) i else (i * srcW / dstW)
                val yy = (y[yRow + sx].toInt() and 0xFF) - 16
                val uvIndex = uvRow + (sx shr 1) * uvPixelStride
                val uu = (u[uvIndex].toInt() and 0xFF) - 128
                val vv = (v[uvIndex].toInt() and 0xFF) - 128
                val c = 1192 * yy.coerceAtLeast(0)
                val r = (c + 1634 * vv) shr 10
                val g = (c - 833 * vv - 400 * uu) shr 10
                val b = (c + 2066 * uu) shr 10
                out[j * dstW + i] = (0xFF shl 24) or (r.coerceIn(0, 255) shl 16) or (g.coerceIn(0, 255) shl 8) or b.coerceIn(0, 255)
            }
        }
    }

    /** ARGB -> YUV 4:2:0 into planes with the given strides (chroma = average of each 2x2 block). */
    fun argbToYuv(
        argb: IntArray, w: Int, h: Int,
        y: ByteArray, yRowStride: Int,
        u: ByteArray, v: ByteArray, uvRowStride: Int, uvPixelStride: Int
    ) {
        for (j in 0 until h) {
            for (i in 0 until w) {
                val p = argb[j * w + i]
                val r = (p shr 16) and 0xFF; val g = (p shr 8) and 0xFF; val b = p and 0xFF
                y[j * yRowStride + i] = (((66 * r + 129 * g + 25 * b + 128) shr 8) + 16).coerceIn(0, 255).toByte()
            }
        }
        for (j in 0 until h / 2) {
            for (i in 0 until w / 2) {
                var r = 0; var g = 0; var b = 0
                for (dy in 0..1) for (dx in 0..1) {
                    val p = argb[(2 * j + dy) * w + 2 * i + dx]
                    r += (p shr 16) and 0xFF; g += (p shr 8) and 0xFF; b += p and 0xFF
                }
                r = r shr 2; g = g shr 2; b = b shr 2
                val k = j * uvRowStride + i * uvPixelStride
                u[k] = (((-38 * r - 74 * g + 112 * b + 128) shr 8) + 128).coerceIn(0, 255).toByte()
                v[k] = (((112 * r - 94 * g - 18 * b + 128) shr 8) + 128).coerceIn(0, 255).toByte()
            }
        }
    }

    /** Rotates clockwise by 0/90/180/270. Returns the new array and its size. */
    fun rotate(src: IntArray, w: Int, h: Int, degrees: Int, dst: IntArray? = null): Triple<IntArray, Int, Int> {
        val d = ((degrees % 360) + 360) % 360
        if (d == 0) return Triple(src, w, h)
        val out = dst?.takeIf { it.size >= w * h } ?: IntArray(w * h)
        when (d) {
            90 -> for (j in 0 until h) for (i in 0 until w) out[i * h + (h - 1 - j)] = src[j * w + i]
            180 -> for (j in 0 until h) for (i in 0 until w) out[(h - 1 - j) * w + (w - 1 - i)] = src[j * w + i]
            270 -> for (j in 0 until h) for (i in 0 until w) out[(w - 1 - i) * h + j] = src[j * w + i]
            else -> throw IllegalArgumentException("Rotation must be a multiple of 90: $degrees")
        }
        return if (d == 180) Triple(out, w, h) else Triple(out, h, w)
    }
}
