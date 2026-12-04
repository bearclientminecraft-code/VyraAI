package com.vyra.eyetransfer.domain.appearance

import com.vyra.eyetransfer.domain.analysis.EyeSide

/**
 * Which anatomical parts the Reference replaces. Every switch only changes the alpha of its own
 * mask, so turning one part off never deforms another.
 */
data class AppearanceElements(
    /** Lid skin and the periocular band around the eye. */
    val eyelids: Boolean = true,
    val lashes: Boolean = true,
    val sclera: Boolean = true,
    val iris: Boolean = true,
    /** Draw the Reference brows. */
    val brows: Boolean = true,
    /** Remove the Target's own brows and rebuild the skin under them. */
    val removeTargetBrows: Boolean = true
)

/** Manual changes of one eye on top of the automatic (Reference-driven) geometry. */
data class SideEyeAdjustments(
    val widthPercent: Float = 0f,
    val heightPercent: Float = 0f,
    val tiltDeg: Float = 0f,
    /** > 0 flattens the lid, < 0 gives a rounder arch (same rule as the global lid shape). */
    val upperLid: Float = 0f,
    val lowerLid: Float = 0f,
    /** Iris offset in eye widths. */
    val irisX: Float = 0f,
    val irisY: Float = 0f,
    val irisSizePercent: Float = 0f
) {
    val isNeutral: Boolean get() = this == SideEyeAdjustments()

    companion object {
        val WIDTH_RANGE = -20f..20f
        val HEIGHT_RANGE = -40f..40f
        val TILT_RANGE = -10f..10f
        val LID_RANGE = -1f..1f
        val IRIS_OFFSET_RANGE = -0.12f..0.12f
        val IRIS_SIZE_RANGE = -20f..20f
    }
}

/** Brow controls. All percentages are relative to the Reference brow adapted to the Target face. */
data class BrowAdjustments(
    val thicknessPercent: Float = 0f,
    val densityPercent: Float = 0f,
    val lengthPercent: Float = 0f,
    val archPercent: Float = 0f,
    /** Vertical move in percent of the eye width (positive = up). */
    val liftPercent: Float = 0f,
    val tiltDeg: Float = 0f,
    /** Optional hair colour 0xRRGGBB; null keeps the Reference colour. */
    val color: Int? = null,
    /** 0 = the brow sits where the Target's brow region is, 1 = Reference brow-to-eye distance. */
    val referencePlacement: Float = 0.35f
) {
    companion object {
        val THICKNESS_RANGE = -40f..60f
        val DENSITY_RANGE = -60f..60f
        val LENGTH_RANGE = -25f..25f
        val ARCH_RANGE = -60f..60f
        val LIFT_RANGE = -20f..20f
        val TILT_RANGE = -10f..10f
    }
}

enum class ControlGroup { UPPER_LID, LOWER_LID, BROW_UPPER, BROW_LOWER }

/** One editable control point: lid points 0..8 (outer → inner), brow points 0..4 (outer → inner). */
data class ControlPointId(val side: EyeSide, val group: ControlGroup, val index: Int)

/** User move of a control point, in units of the eye width, image axes. */
data class PointOffset(val dx: Float, val dy: Float)

data class AppearanceSettings(
    val elements: AppearanceElements = AppearanceElements(),
    val leftEye: SideEyeAdjustments = SideEyeAdjustments(),
    val rightEye: SideEyeAdjustments = SideEyeAdjustments(),
    val brow: BrowAdjustments = BrowAdjustments(),
    val pupilSizePercent: Float = 0f,
    val points: Map<ControlPointId, PointOffset> = emptyMap(),
    val strength: Float = 1f
) {
    fun eye(side: EyeSide) = if (side == EyeSide.LEFT) leftEye else rightEye

    fun withEye(side: EyeSide, adj: SideEyeAdjustments) =
        if (side == EyeSide.LEFT) copy(leftEye = adj) else copy(rightEye = adj)

    fun offsets(side: EyeSide, group: ControlGroup): Map<Int, PointOffset> =
        points.filterKeys { it.side == side && it.group == group }.mapKeys { it.key.index }

    companion object {
        val PUPIL_RANGE = -40f..40f
    }
}
