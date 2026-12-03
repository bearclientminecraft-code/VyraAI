package com.vyra.eyetransfer.domain.models

/** Metadata of the app-private, byte-identical copy of the imported source photograph. */
data class SourceImage(
    val filePath: String,
    val displayName: String,
    /** Width as displayed, i.e. after EXIF orientation. */
    val width: Int,
    /** Height as displayed, i.e. after EXIF orientation. */
    val height: Int,
    /** Width as stored in the file (before EXIF orientation). */
    val storedWidth: Int,
    /** Height as stored in the file (before EXIF orientation). */
    val storedHeight: Int,
    val exifOrientation: Int,
    val sizeBytes: Long,
    val mimeType: String,
    val formatLabel: String
)
