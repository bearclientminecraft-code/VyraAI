package com.vyra.eyetransfer.domain.transfer

import com.vyra.eyetransfer.domain.analysis.EyeSide
import com.vyra.eyetransfer.domain.analysis.FaceFeatureExtractor
import com.vyra.eyetransfer.domain.analysis.FaceFeatures
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * Decides, from the two detections alone, whether a transfer can give a correct result. Anything
 * doubtful is refused with a specific reason instead of producing a wrong image.
 */
object TransferValidator {
    /** Corner distance below which an eye has too few pixels to warp meaningfully. */
    const val MIN_EYE_WIDTH_PX = 18.0
    /** Narrower/wider eye width ratio below which the head is turned too far (one eye foreshortened). */
    const val MIN_EYE_WIDTH_RATIO = 0.55
    /** Allowed disagreement between per-eye scale and inter-eye-distance scale. */
    const val MAX_SCALE_DISAGREEMENT = 1.5
    /** Allowed disagreement between per-eye tilt and face tilt, degrees. */
    const val MAX_TILT_DISAGREEMENT_DEG = 25.0

    fun validate(reference: FaceFeatures, target: FaceFeatures): TransferFailure? {
        val ref = FaceGeometryPx.from(reference, reference.imageWidth, reference.imageHeight)
        val tgt = FaceGeometryPx.from(target, target.imageWidth, target.imageHeight)
        return validate(ref, tgt)
    }

    fun validate(reference: FaceGeometryPx, target: FaceGeometryPx): TransferFailure? {
        checkFace(reference, isReference = true)?.let { return it }
        checkFace(target, isReference = false)?.let { return it }

        val face = FaceAlignment.targetToReference(target, reference) ?: return TransferFailure.INCONSISTENT_LANDMARKS
        for (side in EyeSide.entries) {
            val eye = FaceAlignment.eyeCorners(target.eye(side), reference.eye(side))
                ?: return TransferFailure.INCONSISTENT_LANDMARKS
            val ratio = eye.scale / face.scale
            if (!(ratio <= MAX_SCALE_DISAGREEMENT && ratio >= 1.0 / MAX_SCALE_DISAGREEMENT)) {
                return TransferFailure.INCONSISTENT_LANDMARKS
            }
            val dTilt = abs(EyeTransferPlanner.angleDifferenceDegrees(eye.rotationRadians, face.rotationRadians))
            if (dTilt > MAX_TILT_DISAGREEMENT_DEG) return TransferFailure.INCONSISTENT_LANDMARKS
        }
        return null
    }

    private fun checkFace(f: FaceGeometryPx, isReference: Boolean): TransferFailure? {
        val l = f.leftEye
        val r = f.rightEye
        if (!l.isFinite || !r.isFinite) return TransferFailure.INCONSISTENT_LANDMARKS
        if (min(l.width, r.width) < MIN_EYE_WIDTH_PX) {
            return if (isReference) TransferFailure.REFERENCE_FACE_TOO_SMALL else TransferFailure.TARGET_FACE_TOO_SMALL
        }
        if (min(l.width, r.width) / max(l.width, r.width) < MIN_EYE_WIDTH_RATIO) {
            return if (isReference) TransferFailure.REFERENCE_HEAD_TURNED else TransferFailure.TARGET_HEAD_TURNED
        }
        if (min(l.openness, r.openness) < FaceFeatureExtractor.MIN_OPENNESS) {
            return if (isReference) TransferFailure.REFERENCE_EYES_CLOSED else TransferFailure.TARGET_EYES_CLOSED
        }
        return null
    }
}

/** How much of the Reference photo has to be decoded (power-of-two sampling, see SampleSize). */
object ReferenceScale {
    /** Reference eyes are decoded with at least this many pixels per Target output pixel. */
    const val OVERSAMPLE = 1.25

    /**
     * Largest power-of-two sample size at which the Reference eye still has >= [OVERSAMPLE] times
     * the pixel width of the Target eye in the output. 1 when the Reference is not larger.
     */
    fun sampleSize(referenceEyeWidthFullPx: Double, targetEyeWidthOutputPx: Double): Int {
        if (!(referenceEyeWidthFullPx > 0.0) || !(targetEyeWidthOutputPx > 0.0)) return 1
        val maxShrink = referenceEyeWidthFullPx / (OVERSAMPLE * targetEyeWidthOutputPx)
        var s = 1
        while (s * 2 <= maxShrink && s < 64) s *= 2
        return s
    }

    /** Long-side limit that makes SampleSize.calculate pick exactly [sample] for a w x h photo. */
    fun maxLongSideFor(width: Int, height: Int, sample: Int): Int {
        require(sample >= 1)
        return ceil(max(width, height).toDouble() / sample).toInt()
    }
}
