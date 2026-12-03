package com.vyra.eyetransfer.core.imageprocessing

/** Rotation (clockwise degrees) followed by an optional horizontal mirror. */
data class OrientationTransform(val rotationDegrees: Int, val mirrorAfterRotation: Boolean) {
    val isIdentity: Boolean get() = rotationDegrees == 0 && !mirrorAfterRotation
}

/** Pure-Kotlin EXIF orientation logic (values 1..8 as defined by the EXIF spec). */
object ExifOrientation {
    const val NORMAL = 1

    /** Maps unknown/undefined values to [NORMAL]. */
    fun normalize(orientation: Int): Int = if (orientation in 1..8) orientation else NORMAL

    fun transformFor(orientation: Int): OrientationTransform = when (orientation) {
        2 -> OrientationTransform(0, true)
        3 -> OrientationTransform(180, false)
        4 -> OrientationTransform(180, true)
        5 -> OrientationTransform(90, true)
        6 -> OrientationTransform(90, false)
        7 -> OrientationTransform(270, true)
        8 -> OrientationTransform(270, false)
        else -> OrientationTransform(0, false)
    }

    fun swapsDimensions(orientation: Int): Boolean = orientation in 5..8

    /** Width/height as the user sees the image after orientation is applied. */
    fun orientedSize(width: Int, height: Int, orientation: Int): Pair<Int, Int> =
        if (swapsDimensions(orientation)) height to width else width to height

    fun describe(orientation: Int): String = when (orientation) {
        2 -> "Mirrored horizontally"
        3 -> "Rotated 180°"
        4 -> "Mirrored vertically"
        5 -> "Transposed"
        6 -> "Rotated 90° clockwise"
        7 -> "Transversed"
        8 -> "Rotated 270° clockwise"
        else -> "Normal"
    }
}
