package com.vyra.eyetransfer.core.utilities

import java.util.Locale

object Formatting {
    fun fileSize(
        bytes: Long,
        locale: Locale = Locale.US,
        byteUnit: String = "B",
        kiloUnit: String = "KB",
        megaUnit: String = "MB"
    ): String = when {
        bytes >= 1L shl 20 -> String.format(locale, "%.1f %s", bytes / (1024.0 * 1024.0), megaUnit)
        bytes >= 1L shl 10 -> String.format(locale, "%.1f %s", bytes / 1024.0, kiloUnit)
        else -> "$bytes $byteUnit"
    }

    fun megapixels(width: Int, height: Int, locale: Locale = Locale.US, unit: String = "MP"): String =
        String.format(locale, "%.1f %s", width.toLong() * height / 1_000_000.0, unit)

    /** `m:ss`, or `h:mm:ss` from one hour. Negative input is treated as zero. */
    fun duration(millis: Long): String {
        val totalSeconds = (millis.coerceAtLeast(0L) + 500L) / 1000L
        val h = totalSeconds / 3600
        val m = (totalSeconds % 3600) / 60
        val s = totalSeconds % 60
        return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, s)
        else String.format(Locale.US, "%d:%02d", m, s)
    }

    /** Short container label for a video MIME type, e.g. `video/mp4` -> `MP4`. */
    fun videoFormatLabel(mimeType: String?): String = when (val m = mimeType?.lowercase(Locale.US)) {
        null, "" -> "Video"
        "video/mp4" -> "MP4"
        "video/quicktime" -> "MOV"
        "video/webm" -> "WebM"
        "video/x-matroska" -> "MKV"
        "video/3gpp", "video/3gpp2" -> "3GP"
        else -> m.substringAfter('/').removePrefix("x-").uppercase(Locale.US).ifEmpty { "Video" }
    }
}
