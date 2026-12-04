package com.vyra.eyetransfer.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp

/** Simple line icons drawn on a 24-unit grid (no icon library dependency). Decorative. */
@Composable
fun HomeIcon(color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier.size(24.dp)) {
        val u = size.minDimension / 24f
        val path = Path().apply {
            moveTo(4f * u, 11f * u)
            lineTo(12f * u, 4f * u)
            lineTo(20f * u, 11f * u)
            lineTo(20f * u, 20f * u)
            lineTo(14f * u, 20f * u)
            lineTo(14f * u, 14f * u)
            lineTo(10f * u, 14f * u)
            lineTo(10f * u, 20f * u)
            lineTo(4f * u, 20f * u)
            close()
        }
        drawPath(path, color, style = Stroke(width = 1.8f * u, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

@Composable
fun SettingsIcon(color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier.size(24.dp)) {
        val u = size.minDimension / 24f
        val stroke = Stroke(width = 1.8f * u, cap = StrokeCap.Round)
        val rows = listOf(6f to 15f, 12f to 8f, 18f to 16f) // y to knob x
        for ((y, knob) in rows) {
            drawLine(color, Offset(3f * u, y * u), Offset((knob - 3f) * u, y * u), strokeWidth = stroke.width, cap = StrokeCap.Round)
            drawLine(color, Offset((knob + 3f) * u, y * u), Offset(21f * u, y * u), strokeWidth = stroke.width, cap = StrokeCap.Round)
            drawCircle(color, radius = 2f * u, center = Offset(knob * u, y * u), style = stroke)
        }
    }
}

/** Two eyes joined by an arrow: Photo Eye Transfer tab. */
@Composable
fun TransferIcon(color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier.size(24.dp)) {
        val u = size.minDimension / 24f
        val stroke = Stroke(width = 1.8f * u, cap = StrokeCap.Round, join = StrokeJoin.Round)
        for (cx in listOf(6f, 18f)) {
            val eye = Path().apply {
                moveTo((cx - 4.5f) * u, 8f * u)
                quadraticBezierTo(cx * u, 3f * u, (cx + 4.5f) * u, 8f * u)
                quadraticBezierTo(cx * u, 13f * u, (cx - 4.5f) * u, 8f * u)
                close()
            }
            drawPath(eye, color, style = stroke)
            drawCircle(color, radius = 1.6f * u, center = Offset(cx * u, 8f * u))
        }
        drawLine(color, Offset(6f * u, 18f * u), Offset(18f * u, 18f * u), strokeWidth = stroke.width, cap = StrokeCap.Round)
        drawLine(color, Offset(18f * u, 18f * u), Offset(15f * u, 15.5f * u), strokeWidth = stroke.width, cap = StrokeCap.Round)
        drawLine(color, Offset(18f * u, 18f * u), Offset(15f * u, 20.5f * u), strokeWidth = stroke.width, cap = StrokeCap.Round)
    }
}

/** Eye with a measuring line: Eye Analysis tab. */
@Composable
fun AnalysisIcon(color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier.size(24.dp)) {
        val u = size.minDimension / 24f
        val stroke = Stroke(width = 1.8f * u, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val eye = Path().apply {
            moveTo(3f * u, 13f * u)
            quadraticBezierTo(12f * u, 4f * u, 21f * u, 11f * u)
            quadraticBezierTo(12f * u, 20f * u, 3f * u, 13f * u)
            close()
        }
        drawPath(eye, color, style = stroke)
        drawCircle(color, radius = 2.4f * u, center = Offset(12f * u, 12.2f * u), style = stroke)
        drawLine(color, Offset(2f * u, 15f * u), Offset(22f * u, 9f * u), strokeWidth = 1.2f * u, cap = StrokeCap.Round)
    }
}

@Composable
fun VideoIcon(color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier.size(24.dp)) {
        val u = size.minDimension / 24f
        val stroke = Stroke(width = 1.8f * u, cap = StrokeCap.Round, join = StrokeJoin.Round)
        drawRoundRect(color, topLeft = Offset(2f * u, 6f * u), size = androidx.compose.ui.geometry.Size(14f * u, 12f * u),
            cornerRadius = androidx.compose.ui.geometry.CornerRadius(2f * u), style = stroke)
        val tri = Path().apply { moveTo(16f * u, 10f * u); lineTo(22f * u, 7f * u); lineTo(22f * u, 17f * u); lineTo(16f * u, 14f * u); close() }
        drawPath(tri, color, style = stroke)
    }
}
