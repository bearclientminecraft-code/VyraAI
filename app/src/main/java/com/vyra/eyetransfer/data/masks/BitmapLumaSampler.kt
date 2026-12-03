package com.vyra.eyetransfer.data.masks

import android.graphics.Bitmap
import android.graphics.Color
import com.vyra.eyetransfer.core.masks.LumaSampler

/**
 * Luminance from an oriented bitmap that may be down-sampled: coordinates are given in the
 * full-resolution oriented image ([imageWidth] x [imageHeight]) and mapped onto the bitmap.
 */
class BitmapLumaSampler(
    private val bitmap: Bitmap,
    private val imageWidth: Int,
    private val imageHeight: Int
) : LumaSampler {
    override fun luma(x: Float, y: Float): Float? {
        if (!(x >= 0f && y >= 0f && x < imageWidth && y < imageHeight)) return null
        val bx = (x * bitmap.width / imageWidth).toInt().coerceIn(0, bitmap.width - 1)
        val by = (y * bitmap.height / imageHeight).toInt().coerceIn(0, bitmap.height - 1)
        val c = bitmap.getPixel(bx, by)
        return 0.299f * Color.red(c) + 0.587f * Color.green(c) + 0.114f * Color.blue(c)
    }
}
