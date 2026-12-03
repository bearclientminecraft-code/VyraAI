package com.vyra.eyetransfer.domain.models

enum class InvalidVideoReason { EMPTY, NO_VIDEO_TRACK, UNREADABLE }

/** The selected file cannot be used as a target video. The UI maps [reason] to a localized message. */
class InvalidVideoException(val reason: InvalidVideoReason) : Exception(reason.name)
