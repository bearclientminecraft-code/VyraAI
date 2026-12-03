package com.vyra.eyetransfer.core.imageprocessing

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import com.vyra.eyetransfer.domain.models.InvalidImageException
import com.vyra.eyetransfer.domain.models.InvalidReason
import com.vyra.eyetransfer.domain.models.SourceImage

class ImageMemoryException(message: String) : Exception(message)

/**
 * Display-only, possibly down-scaled bitmap. Only the UI uses this type.
 * Analysis/AI code must NOT take pixels from here — use [ProcessingImageLoader].
 */
class PreviewImage(val bitmap: Bitmap, val sampleSize: Int) {
    val isDownscaled: Boolean get() = sampleSize > 1
}

/**
 * Orientation-corrected bitmap decoded for processing at a deliberately chosen resolution.
 * [sampleSize] == 1 means every source pixel is present.
 */
class ProcessingImage(val bitmap: Bitmap, val sampleSize: Int) {
    val isFullResolution: Boolean get() = sampleSize == 1
}

object BitmapOrientation {
    /** Returns [bitmap] itself for orientation 1, otherwise a new bitmap (the input is recycled). */
    fun apply(bitmap: Bitmap, exifOrientation: Int): Bitmap {
        val t = ExifOrientation.transformFor(exifOrientation)
        if (t.isIdentity) return bitmap
        val m = Matrix()
        if (t.rotationDegrees != 0) m.postRotate(t.rotationDegrees.toFloat())
        if (t.mirrorAfterRotation) m.postScale(-1f, 1f)
        val out = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, m, true)
        if (out !== bitmap) bitmap.recycle()
        return out
    }
}

internal object OrientedDecoder {
    /**
     * Decodes [path] (read-only) and applies EXIF orientation.
     * With [maxLongSide] == null the full resolution is decoded and an OutOfMemoryError is
     * reported as [ImageMemoryException] — the resolution is never silently reduced.
     * With a limit, the sample size is increased on OOM and the final size is reported.
     */
    fun decode(path: String, exifOrientation: Int, maxLongSide: Int?, maxAttempts: Int = 4): Pair<Bitmap, Int> {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            throw InvalidImageException(InvalidReason.CORRUPTED, "The image file could not be read.")
        }
        var sample = if (maxLongSide == null) 1 else SampleSize.calculate(bounds.outWidth, bounds.outHeight, maxLongSide)
        var attempt = 0
        while (true) {
            var decoded: Bitmap? = null
            try {
                val opts = BitmapFactory.Options().apply {
                    inSampleSize = sample
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                }
                val raw = BitmapFactory.decodeFile(path, opts)
                    ?: throw InvalidImageException(InvalidReason.CORRUPTED, "The image data could not be decoded.")
                decoded = raw
                val oriented = BitmapOrientation.apply(raw, exifOrientation)
                return oriented to sample
            } catch (oom: OutOfMemoryError) {
                decoded?.let { if (!it.isRecycled) it.recycle() }
                attempt++
                if (maxLongSide == null || attempt >= maxAttempts) {
                    throw ImageMemoryException(
                        "Not enough memory to load this image. Close other apps and try again."
                    )
                }
                sample *= 2
            }
        }
    }
}

object PreviewDecoder {
    const val DEFAULT_MAX_LONG_SIDE = 2048

    fun decode(path: String, exifOrientation: Int, maxLongSide: Int = DEFAULT_MAX_LONG_SIDE): PreviewImage {
        val (bitmap, sample) = OrientedDecoder.decode(path, exifOrientation, maxLongSide)
        return PreviewImage(bitmap, sample)
    }
}

/** The one entry point future analysis code must use to get pixels. Never touches the UI preview. */
object ProcessingImageLoader {
    /** [maxLongSide] == null decodes the original resolution (may throw [ImageMemoryException]). */
    fun load(image: SourceImage, maxLongSide: Int? = null): ProcessingImage {
        val (bitmap, sample) = OrientedDecoder.decode(image.filePath, image.exifOrientation, maxLongSide)
        return ProcessingImage(bitmap, sample)
    }
}
