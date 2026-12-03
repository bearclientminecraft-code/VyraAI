package com.vyra.eyetransfer.core.imageprocessing

object ImageFormats {
    fun extensionFor(mimeType: String?): String = when (mimeType?.lowercase()) {
        "image/jpeg", "image/jpg" -> "jpg"
        "image/png" -> "png"
        "image/webp" -> "webp"
        "image/heic" -> "heic"
        "image/heif" -> "heif"
        "image/gif" -> "gif"
        "image/bmp" -> "bmp"
        else -> "img"
    }
}
