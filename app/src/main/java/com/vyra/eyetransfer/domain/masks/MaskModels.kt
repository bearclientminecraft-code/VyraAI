package com.vyra.eyetransfer.domain.masks

import com.vyra.eyetransfer.domain.analysis.EyeSide

/**
 * All coordinates in this package are continuous PIXELS of the ORIENTED, full-resolution image
 * (EXIF already applied, origin top-left, x right, y down). Pixel i covers [i, i+1).
 * The detector (domain.analysis) works in NORMALIZED 0..1 coordinates instead; [Pt] is a separate
 * type so the two can never be mixed up by accident. Conversion happens once, in MaskBuilder.
 */
data class Pt(val x: Float, val y: Float)

data class PxBox(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top
}

/** A control point of a closed smooth outline. A [sharp] point stays a corner (eye corner, brow end). */
data class ShapePoint(val p: Pt, val sharp: Boolean = false)

/** Closed outline through [points] (smooth Hermite/Catmull-Rom spline, corners at sharp points). */
data class ClosedShape(val points: List<ShapePoint>) {
    init {
        require(points.size >= MIN_POINTS) { "A shape needs at least $MIN_POINTS points" }
    }

    companion object {
        const val MIN_POINTS = 4
    }
}

data class Circle(val center: Pt, val radius: Float)

/** Where the pupil circle comes from. Only [MEASURED] comes from the photo's pixels. */
enum class PupilSource {
    /** Estimated from luminance along rays inside the iris (see PupilEstimator). */
    MEASURED,
    /** Not measurable on this photo: [com.vyra.eyetransfer.core.masks.MaskBuilder.PUPIL_FALLBACK_RATIO] of the iris radius. Uncalibrated. */
    ASSUMED_RATIO,
    /** The user adjusted the pupil circle by hand. */
    MANUAL
}

/**
 * Widths are ratios of the eye width (bounds width of the eye opening), so they follow edits.
 * The defaults are starting values and are NOT calibrated on data.
 */
data class EyeLayerParams(
    /** Width of the eyelid band around the opening. */
    val lidBandRatio: Float = DEFAULT_LID_BAND,
    /** How far the periocular "surround" mask reaches beyond the opening. */
    val surroundRatio: Float = DEFAULT_SURROUND,
    /** Edge ramp in pixels (1 = plain anti-aliasing). */
    val edgeSoftnessPx: Float = DEFAULT_SOFTNESS
) {
    companion object {
        const val DEFAULT_LID_BAND = 0.10f
        const val DEFAULT_SURROUND = 0.45f
        const val DEFAULT_SOFTNESS = 1f
        const val MIN_LID_BAND = 0.02f
        const val MAX_LID_BAND = 0.40f
        const val MIN_SURROUND = 0.10f
        const val MAX_SURROUND = 1.50f
        const val MIN_SOFTNESS = 0.5f
        const val MAX_SOFTNESS = 12f
    }
}

enum class RegionKind { EYE, BROW, NOSE_BRIDGE }

/** Sides follow the detection convention: the SUBJECT's left/right. */
enum class RegionId(val key: String, val kind: RegionKind, val side: EyeSide?) {
    LEFT_EYE("left_eye", RegionKind.EYE, EyeSide.LEFT),
    RIGHT_EYE("right_eye", RegionKind.EYE, EyeSide.RIGHT),
    LEFT_BROW("left_brow", RegionKind.BROW, EyeSide.LEFT),
    RIGHT_BROW("right_brow", RegionKind.BROW, EyeSide.RIGHT),
    NOSE_BRIDGE("nose_bridge", RegionKind.NOSE_BRIDGE, null);

    companion object {
        fun fromKey(key: String): RegionId? = entries.firstOrNull { it.key == key }
    }
}

/** What a gesture on an eye region changes. Brows and the nose bridge only have [SHAPE]. */
enum class EditTarget { SHAPE, IRIS, PUPIL }

data class EyeMask(
    val id: RegionId,
    /** Visible eye opening (palpebral fissure): sclera + iris + pupil, bounded by the lid edges. */
    val opening: ClosedShape,
    val iris: Circle,
    val pupil: Circle,
    val pupilSource: PupilSource,
    val params: EyeLayerParams = EyeLayerParams(),
    val edited: Boolean = false
) {
    init { require(id.kind == RegionKind.EYE) { "EyeMask needs an eye region id" } }
}

/** Eyebrow or nose-bridge outline. */
data class ShapeMask(
    val id: RegionId,
    val shape: ClosedShape,
    val edited: Boolean = false
) {
    init { require(id.kind != RegionKind.EYE) { "ShapeMask is for brows and the nose bridge" } }
}

enum class MaskWarning {
    /** The pupil circle of at least one eye is an assumed ratio of the iris, not measured. */
    PUPIL_NOT_MEASURED,
    /** At least one eye was nearly closed during detection: opening and iris may be unreliable. */
    EYE_PARTLY_CLOSED,
    /** A derived outline reached outside the photo and was clamped to its edge. */
    REGION_CLIPPED_TO_IMAGE
}

data class MaskSet(
    val imageWidth: Int,
    val imageHeight: Int,
    val leftEye: EyeMask,
    val rightEye: EyeMask,
    val leftBrow: ShapeMask,
    val rightBrow: ShapeMask,
    val noseBridge: ShapeMask,
    val warnings: Set<MaskWarning> = emptySet()
) {
    init { require(imageWidth > 0 && imageHeight > 0) { "image size must be positive" } }

    fun eye(id: RegionId): EyeMask = when (id) {
        RegionId.LEFT_EYE -> leftEye
        RegionId.RIGHT_EYE -> rightEye
        else -> throw IllegalArgumentException("$id is not an eye")
    }

    fun shapeMask(id: RegionId): ShapeMask = when (id) {
        RegionId.LEFT_BROW -> leftBrow
        RegionId.RIGHT_BROW -> rightBrow
        RegionId.NOSE_BRIDGE -> noseBridge
        else -> throw IllegalArgumentException("$id is not a brow or nose bridge")
    }

    fun withEye(e: EyeMask): MaskSet = if (e.id == RegionId.LEFT_EYE) copy(leftEye = e) else copy(rightEye = e)

    fun withShapeMask(m: ShapeMask): MaskSet = when (m.id) {
        RegionId.LEFT_BROW -> copy(leftBrow = m)
        RegionId.RIGHT_BROW -> copy(rightBrow = m)
        else -> copy(noseBridge = m)
    }

    /** The editable outline of any region (the eye opening for eyes). */
    fun outline(id: RegionId): ClosedShape = if (id.kind == RegionKind.EYE) eye(id).opening else shapeMask(id).shape

    fun isEdited(id: RegionId): Boolean = if (id.kind == RegionKind.EYE) eye(id).edited else shapeMask(id).edited
}

enum class MaskFailure {
    /** An eye contour is collapsed or self-intersecting. */
    DEGENERATE_EYE,
    DEGENERATE_BROW,
    /** The inner eye corners are too close or the brows/eyes are not arranged as expected. */
    DEGENERATE_NOSE_BRIDGE
}

sealed interface MaskBuildResult {
    data class Success(val masks: MaskSet) : MaskBuildResult
    data class Failure(val reason: MaskFailure, val region: RegionId? = null) : MaskBuildResult
}

/** Integer pixel rectangle [left, right) x [top, bottom) in oriented image pixels. */
data class IntRect(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top
    val isEmpty: Boolean get() = width <= 0 || height <= 0
}

/** 8-bit coverage (0 = outside, 255 = inside) for [rect], row-major. */
class AlphaLayer(val rect: IntRect, val data: ByteArray) {
    init { require(data.size.toLong() == rect.width.toLong() * rect.height.toLong()) { "data size does not match rect" } }
}

enum class EyeLayer(val key: String) {
    /** Visible eye: sclera + iris + pupil inside the lid edges. */
    OPENING("opening"),
    /** Visible iris: iris circle clipped by the opening. */
    IRIS("iris"),
    /** Visible pupil: pupil circle clipped by the iris. */
    PUPIL("pupil"),
    /** Band of skin/lid around the opening (without the opening itself). */
    EYELIDS("eyelids"),
    /** Whole periocular area: opening + lids + skin up to the surround margin. Contains all other layers. */
    SURROUND("surround")
}
