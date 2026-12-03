package com.vyra.eyetransfer.domain.analysis

import com.vyra.eyetransfer.domain.models.SourceImage

enum class AnalysisFailure {
    /** The landmark model file is missing or could not be loaded. */
    MODEL_UNAVAILABLE,
    IMAGE_UNREADABLE,
    OUT_OF_MEMORY,
    NO_FACE,
    EYES_OUT_OF_FRAME,
    /** The decoded pixels do not have the shape of the oriented photo, so coordinates could not be trusted. */
    ORIENTATION_MISMATCH,
    DETECTION_FAILED
}

sealed interface AnalysisResult {
    data class Failure(val reason: AnalysisFailure) : AnalysisResult
    data class Success(val features: FaceFeatures) : AnalysisResult
}

/** Detects the face and its landmarks in a stored photo. Detection only: nothing is modified or transferred. */
interface SourceImageAnalyzer {
    suspend fun analyze(image: SourceImage): AnalysisResult
}
