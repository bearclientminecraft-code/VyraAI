package com.vyra.eyetransfer.domain.models

/** Metadata of the app-private, byte-identical copy of the imported target video. */
data class TargetVideo(
    val filePath: String,
    val displayName: String,
    /** Width as displayed, i.e. after the rotation stored in the video. */
    val width: Int,
    /** Height as displayed, i.e. after the rotation stored in the video. */
    val height: Int,
    val durationMs: Long,
    val sizeBytes: Long,
    val mimeType: String?,
    val formatLabel: String
)
