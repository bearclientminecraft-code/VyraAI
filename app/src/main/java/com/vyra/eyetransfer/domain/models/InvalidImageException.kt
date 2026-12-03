package com.vyra.eyetransfer.domain.models

enum class InvalidReason { EMPTY, UNSUPPORTED_FORMAT, CORRUPTED, TRUNCATED, DIMENSIONS, UNREADABLE }

/** The selected file cannot be used as a source image. [message] is safe to show to the user. */
class InvalidImageException(val reason: InvalidReason, message: String) : Exception(message)
