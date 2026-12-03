package com.vyra.eyetransfer.ui.screens

import com.vyra.eyetransfer.R
import com.vyra.eyetransfer.domain.analysis.AnalysisFailure
import com.vyra.eyetransfer.domain.analysis.AnalysisWarning
import com.vyra.eyetransfer.ui.UiText

object AnalysisMessages {
    fun forFailure(reason: AnalysisFailure): UiText = UiText(
        when (reason) {
            AnalysisFailure.MODEL_UNAVAILABLE -> R.string.err_analysis_model
            AnalysisFailure.IMAGE_UNREADABLE -> R.string.err_analysis_image
            AnalysisFailure.OUT_OF_MEMORY -> R.string.err_memory
            AnalysisFailure.NO_FACE -> R.string.err_analysis_no_face
            AnalysisFailure.EYES_OUT_OF_FRAME -> R.string.err_analysis_eyes_out
            AnalysisFailure.ORIENTATION_MISMATCH -> R.string.err_analysis_orientation
            AnalysisFailure.DETECTION_FAILED -> R.string.err_analysis_failed
        }
    )

    fun forWarning(warning: AnalysisWarning, faceCount: Int): UiText = when (warning) {
        AnalysisWarning.MULTIPLE_FACES -> UiText(R.string.warn_multiple_faces, listOf(faceCount))
        AnalysisWarning.SMALL_FACE -> UiText(R.string.warn_small_face)
        AnalysisWarning.LEFT_EYE_CLOSED -> UiText(R.string.warn_left_eye_closed)
        AnalysisWarning.RIGHT_EYE_CLOSED -> UiText(R.string.warn_right_eye_closed)
    }
}
