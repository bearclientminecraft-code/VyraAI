package com.vyra.eyetransfer.core.videoprocessing

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.os.Build
import kotlin.math.roundToInt

/** Preview frame for the UI only. It must never be used as input for processing. */
object VideoThumbnail {
    /**
     * Returns a frame scaled so its long side is at most [maxSide], or null when the frame cannot
     * be read (the video is then shown without a picture).
     */
    fun extract(path: String, displayWidth: Int, displayHeight: Int, durationMs: Long, maxSide: Int = 1024): Bitmap? {
        if (displayWidth <= 0 || displayHeight <= 0) return null
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(path)
            val scale = minOf(1f, maxSide.toFloat() / maxOf(displayWidth, displayHeight))
            val w = maxOf(1, (displayWidth * scale).roundToInt())
            val h = maxOf(1, (displayHeight * scale).roundToInt())
            val timeUs = minOf(1_000_000L, durationMs.coerceAtLeast(0L) * 1000L / 2L)
            if (Build.VERSION.SDK_INT >= 27) {
                retriever.getScaledFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, w, h)
            } else {
                retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)?.let { full ->
                    if (full.width <= w && full.height <= h) {
                        full
                    } else {
                        val scaled = Bitmap.createScaledBitmap(full, w, h, true)
                        if (scaled !== full) full.recycle()
                        scaled
                    }
                }
            }
        } catch (e: RuntimeException) {
            null
        } catch (e: OutOfMemoryError) {
            null
        } finally {
            retriever.release()
        }
    }
}
