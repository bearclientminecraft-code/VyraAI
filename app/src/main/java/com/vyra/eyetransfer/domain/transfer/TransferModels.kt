package com.vyra.eyetransfer.domain.transfer

import com.vyra.eyetransfer.domain.analysis.EyeSide

/** User-adjustable processing options. All of them change the computed result; none is cosmetic. */
data class TransferParams(
    /** 0..1: how strongly the warped Reference eye replaces the Target eye inside the mask. */
    val strength: Float = 1f,
    /** Match colour and low-frequency lighting of the Reference eye region to the Target. */
    val matchColor: Boolean = true,
    /** Match sharpness / grain of the Reference eye region to the Target. */
    val matchTexture: Boolean = true
) {
    init {
        require(strength in 0f..1f) { "strength must be in 0..1" }
    }

    companion object {
        const val MIN_STRENGTH = 0.3f
    }
}

/** Reasons the transfer refuses to produce a result (instead of producing a wrong one). */
enum class TransferFailure {
    /** Reference and Target are the same file (identical bytes). */
    SAME_PHOTO,
    REFERENCE_EYES_CLOSED,
    TARGET_EYES_CLOSED,
    REFERENCE_FACE_TOO_SMALL,
    TARGET_FACE_TOO_SMALL,
    REFERENCE_HEAD_TURNED,
    TARGET_HEAD_TURNED,
    /** Eye-level and face-level landmarks disagree too much (bad detection). */
    INCONSISTENT_LANDMARKS,
    /** Part of the Reference eye region needed by the warp lies outside the Reference photo. */
    REFERENCE_EYE_CUT_OFF,
    /** No fold-free warp could be computed for an eye. */
    WARP_FAILED
}

/** Which warp model was finally used for an eye (the spline is tried first). */
enum class WarpModel { THIN_PLATE_SPLINE, SMOOTHED_SPLINE, AFFINE }

enum class TextureAction { NONE, SOFTENED, GRAIN_ADDED }

/** What happened to one eye. Shown to the user as processing details. */
data class EyeRenderReport(
    val side: EyeSide,
    val model: WarpModel,
    /** Target pixels that were changed (mask > 0). */
    val changedPixels: Int,
    /** Reference -> Target scale of the eye (corner distance ratio). */
    val scale: Double,
    /** Rotation applied to the Reference eye, degrees. */
    val rotationDegrees: Double,
    val lumaGain: Double,
    val textureAction: TextureAction
)
