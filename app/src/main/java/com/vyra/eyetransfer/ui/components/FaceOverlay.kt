package com.vyra.eyetransfer.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import com.vyra.eyetransfer.core.geometry.Coordinates
import com.vyra.eyetransfer.core.geometry.OverlayGeometry
import com.vyra.eyetransfer.core.geometry.OverlayRole
import com.vyra.eyetransfer.core.geometry.OverlayShape
import com.vyra.eyetransfer.domain.analysis.FaceFeatures
import com.vyra.eyetransfer.ui.theme.VyraColors

object OverlayColors {
    val EyeOutline = Color(0xFFFFFFFF)
    val Eyebrow = Color(0xFFB0B0B0)
    val Corner = Color(0xFFFFD54F)
    val Iris = VyraColors.AccentText
}

/**
 * Draws detected eye/eyebrow geometry over the photo. Must be placed inside the photo's own box
 * (see ZoomableImage `overlay`), so it zooms and pans with the image. [bitmapWidth] x [bitmapHeight]
 * is the size of the bitmap shown underneath; the shapes are positioned with the same "fit" rectangle
 * the Image uses, so they line up exactly. Line widths stay constant on screen while zooming.
 */
@Composable
fun FaceOverlay(
    features: FaceFeatures,
    bitmapWidth: Int,
    bitmapHeight: Int,
    zoom: Float,
    modifier: Modifier = Modifier.fillMaxSize()
) {
    Canvas(modifier) {
        val fit = Coordinates.fit(size.width, size.height, bitmapWidth, bitmapHeight)
        val line = 1.5.dp.toPx() / zoom
        val dot = 3.dp.toPx() / zoom
        for (shape in OverlayGeometry.shapes(features, fit)) {
            val color = when (shape.role) {
                OverlayRole.EYE_OUTLINE -> OverlayColors.EyeOutline
                OverlayRole.EYEBROW -> OverlayColors.Eyebrow
                OverlayRole.EYE_CORNER -> OverlayColors.Corner
                OverlayRole.IRIS, OverlayRole.IRIS_CENTER -> OverlayColors.Iris
            }
            when (shape) {
                is OverlayShape.Polygon -> {
                    val path = Path()
                    shape.points.forEachIndexed { i, p -> if (i == 0) path.moveTo(p.x, p.y) else path.lineTo(p.x, p.y) }
                    path.close()
                    drawPath(path, color, style = Stroke(width = line, join = StrokeJoin.Round))
                }
                is OverlayShape.Circle ->
                    drawCircle(color, shape.radius, Offset(shape.center.x, shape.center.y), style = Stroke(width = line))
                is OverlayShape.Dot ->
                    drawCircle(color, dot, Offset(shape.center.x, shape.center.y))
            }
        }
    }
}

@Composable
fun legendColor(role: OverlayRole): Color = when (role) {
    OverlayRole.EYE_OUTLINE -> OverlayColors.EyeOutline
    OverlayRole.EYEBROW -> OverlayColors.Eyebrow
    OverlayRole.EYE_CORNER -> OverlayColors.Corner
    OverlayRole.IRIS, OverlayRole.IRIS_CENTER -> OverlayColors.Iris
}
