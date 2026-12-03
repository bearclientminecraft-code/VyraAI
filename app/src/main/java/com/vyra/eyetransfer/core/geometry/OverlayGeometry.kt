package com.vyra.eyetransfer.core.geometry

import com.vyra.eyetransfer.domain.analysis.EyeLandmarks
import com.vyra.eyetransfer.domain.analysis.EyebrowLandmarks
import com.vyra.eyetransfer.domain.analysis.FaceFeatures
import com.vyra.eyetransfer.domain.analysis.PointF2

enum class OverlayRole { EYE_OUTLINE, EYEBROW, EYE_CORNER, IRIS, IRIS_CENTER }

/** A shape in view pixels, ready to draw. */
sealed interface OverlayShape {
    val role: OverlayRole

    data class Polygon(override val role: OverlayRole, val points: List<PointF2>) : OverlayShape
    data class Dot(override val role: OverlayRole, val center: PointF2) : OverlayShape
    data class Circle(override val role: OverlayRole, val center: PointF2, val radius: Float) : OverlayShape
}

/** Converts detected features into view-space shapes for the given "fit" rectangle. Pure, so it is unit-tested. */
object OverlayGeometry {
    fun shapes(features: FaceFeatures, fit: RectF2): List<OverlayShape> {
        if (fit.width <= 0f || fit.height <= 0f) return emptyList()
        val out = ArrayList<OverlayShape>()
        val pxToView = fit.width / features.imageWidth // uniform scale: pixels of the full photo -> view pixels
        for (eye in listOf(features.leftEye, features.rightEye)) addEye(eye, fit, pxToView, features, out)
        for (brow in listOf(features.leftEyebrow, features.rightEyebrow)) addBrow(brow, fit, out)
        return out
    }

    private fun addEye(eye: EyeLandmarks, fit: RectF2, pxToView: Float, f: FaceFeatures, out: MutableList<OverlayShape>) {
        out += OverlayShape.Polygon(OverlayRole.EYE_OUTLINE, eye.outline.map { Coordinates.imageToView(it, fit) })
        val center = Coordinates.imageToView(eye.irisCenter, fit)
        out += OverlayShape.Circle(OverlayRole.IRIS, center, eye.irisRadiusPx(f.imageWidth, f.imageHeight) * pxToView)
        out += OverlayShape.Dot(OverlayRole.IRIS_CENTER, center)
        out += OverlayShape.Dot(OverlayRole.EYE_CORNER, Coordinates.imageToView(eye.outerCorner, fit))
        out += OverlayShape.Dot(OverlayRole.EYE_CORNER, Coordinates.imageToView(eye.innerCorner, fit))
    }

    private fun addBrow(brow: EyebrowLandmarks, fit: RectF2, out: MutableList<OverlayShape>) {
        out += OverlayShape.Polygon(OverlayRole.EYEBROW, brow.outline.map { Coordinates.imageToView(it, fit) })
    }
}
