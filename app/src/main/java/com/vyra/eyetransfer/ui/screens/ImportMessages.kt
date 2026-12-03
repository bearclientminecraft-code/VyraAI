package com.vyra.eyetransfer.ui.screens

import com.vyra.eyetransfer.R
import com.vyra.eyetransfer.core.imageprocessing.ImageMemoryException
import com.vyra.eyetransfer.domain.models.InvalidImageException
import com.vyra.eyetransfer.domain.models.InvalidReason
import com.vyra.eyetransfer.domain.models.InvalidVideoException
import com.vyra.eyetransfer.domain.models.InvalidVideoReason
import com.vyra.eyetransfer.ui.UiText
import java.io.FileNotFoundException
import java.io.IOException

/** Maps failures to short, localized, actionable messages. Raw exception text is never shown. */
object ImportMessages {
    val BUSY = UiText(R.string.err_busy)

    fun forThrowable(t: Throwable): UiText = UiText(
        when (t) {
            is InvalidImageException -> when (t.reason) {
                InvalidReason.EMPTY -> R.string.err_file_empty
                InvalidReason.UNSUPPORTED_FORMAT -> R.string.err_unsupported_format
                InvalidReason.CORRUPTED -> R.string.err_image_corrupted
                InvalidReason.TRUNCATED -> R.string.err_image_truncated
                InvalidReason.DIMENSIONS -> R.string.err_image_dimensions
                InvalidReason.UNREADABLE -> R.string.err_image_unreadable
            }
            is InvalidVideoException -> when (t.reason) {
                InvalidVideoReason.EMPTY -> R.string.err_file_empty
                InvalidVideoReason.NO_VIDEO_TRACK -> R.string.err_video_no_track
                InvalidVideoReason.UNREADABLE -> R.string.err_video_unreadable
            }
            is ImageMemoryException -> R.string.err_memory
            is OutOfMemoryError -> R.string.err_memory
            is SecurityException -> R.string.err_permission
            is FileNotFoundException -> R.string.err_not_found
            is IOException -> R.string.err_io
            else -> R.string.err_generic
        }
    )
}
