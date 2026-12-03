package com.vyra.eyetransfer.ui.transfer

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vyra.eyetransfer.R
import com.vyra.eyetransfer.core.geometry.Coordinates
import com.vyra.eyetransfer.ui.components.MediaFrame
import com.vyra.eyetransfer.ui.theme.VyraColors
import kotlin.math.roundToInt

/**
 * Before / after comparison: the result is drawn in full, the original Target is drawn on top and
 * clipped to the left of a movable divider. Drag or tap on the image, or use the slider.
 * Both bitmaps have the same framing (they are made from the same decoded Target).
 */
@Composable
fun BeforeAfterCompare(before: ImageBitmap, after: ImageBitmap) {
    var split by remember(before, after) { mutableFloatStateOf(0.5f) }
    val description = stringResource(R.string.transfer_compare_description, (split * 100).roundToInt())
    Column(Modifier.fillMaxWidth()) {
        MediaFrame(loadingMessage = null, dimWhenLoading = false) {
            Canvas(
                Modifier
                    .fillMaxSize()
                    .semantics { contentDescription = description }
                    .pointerInput(after) {
                        detectTapGestures { p -> split = splitAt(p.x, size.width.toFloat(), size.height.toFloat(), after) }
                    }
                    .pointerInput(after) {
                        detectDragGestures { change, _ ->
                            split = splitAt(change.position.x, size.width.toFloat(), size.height.toFloat(), after)
                        }
                    }
            ) {
                val fit = Coordinates.fit(size.width, size.height, after.width, after.height)
                val dstOffset = IntOffset(fit.left.roundToInt(), fit.top.roundToInt())
                val dstSize = IntSize(fit.width.roundToInt().coerceAtLeast(1), fit.height.roundToInt().coerceAtLeast(1))
                drawImage(after, dstOffset = dstOffset, dstSize = dstSize, filterQuality = FilterQuality.Medium)
                val xSplit = fit.left + fit.width * split
                clipRect(left = fit.left, top = fit.top, right = xSplit, bottom = fit.bottom) {
                    drawImage(before, dstOffset = dstOffset, dstSize = dstSize, filterQuality = FilterQuality.Medium)
                }
                drawLine(Color.White, Offset(xSplit, fit.top), Offset(xSplit, fit.bottom), strokeWidth = 2.dp.toPx())
                drawCircle(Color.White, radius = 7.dp.toPx(), center = Offset(xSplit, fit.top + fit.height / 2f))
                drawCircle(VyraColors.Accent, radius = 4.dp.toPx(), center = Offset(xSplit, fit.top + fit.height / 2f))
            }
            Text(
                stringResource(R.string.transfer_label_before), color = Color.White, fontSize = 11.sp,
                modifier = Modifier.align(Alignment.TopStart).padding(8.dp)
            )
            Text(
                stringResource(R.string.transfer_label_after), color = Color.White, fontSize = 11.sp,
                modifier = Modifier.align(Alignment.TopEnd).padding(8.dp)
            )
        }
        Slider(
            value = split, onValueChange = { split = it },
            colors = SliderDefaults.colors(thumbColor = VyraColors.Accent, activeTrackColor = VyraColors.Accent),
            modifier = Modifier.fillMaxWidth()
        )
    }
}

private fun splitAt(x: Float, viewW: Float, viewH: Float, image: ImageBitmap): Float {
    val fit = Coordinates.fit(viewW, viewH, image.width, image.height)
    if (fit.width <= 0f) return 0.5f
    return ((x - fit.left) / fit.width).coerceIn(0f, 1f)
}
