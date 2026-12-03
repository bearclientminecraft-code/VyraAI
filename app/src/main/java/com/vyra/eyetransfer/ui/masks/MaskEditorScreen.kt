package com.vyra.eyetransfer.ui.masks

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vyra.eyetransfer.R
import com.vyra.eyetransfer.core.masks.GestureMapping
import com.vyra.eyetransfer.core.masks.ViewTransform
import com.vyra.eyetransfer.core.masks.Geometry
import com.vyra.eyetransfer.domain.masks.Pt
import com.vyra.eyetransfer.domain.masks.EditTarget
import com.vyra.eyetransfer.domain.masks.EyeLayerParams
import com.vyra.eyetransfer.domain.masks.MaskSet
import com.vyra.eyetransfer.domain.masks.MaskWarning
import com.vyra.eyetransfer.domain.masks.PupilSource
import com.vyra.eyetransfer.domain.masks.RegionId
import com.vyra.eyetransfer.domain.masks.RegionKind
import com.vyra.eyetransfer.ui.asString
import com.vyra.eyetransfer.ui.components.ErrorRow
import com.vyra.eyetransfer.ui.components.VyraButton
import com.vyra.eyetransfer.ui.screens.PreviewState
import com.vyra.eyetransfer.ui.screens.SourceViewModel
import com.vyra.eyetransfer.ui.theme.VyraColors
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Prepare, correct and save the eye / eyebrow / nose-bridge masks of the Reference Photo.
 * One finger edits (according to the tool), two fingers zoom and pan the view.
 */
@Composable
fun MaskEditorScreen(reference: SourceViewModel, editor: MaskEditorViewModel, onClose: () -> Unit) {
    val ref by reference.state.collectAsStateWithLifecycle()
    val st by editor.state.collectAsStateWithLifecycle()
    val image = ref.image
    val preview = ref.preview
    val features = ref.features
    var confirmLeave by remember { mutableStateOf(false) }

    LaunchedEffect(image?.filePath, features) {
        if (image != null && features != null) editor.openIfNeeded(image, features)
    }
    val leave: () -> Unit = {
        if (st.dirty && !confirmLeave) {
            confirmLeave = true
        } else {
            onClose()
        }
    }
    BackHandler(onBack = leave)

    Column(Modifier.fillMaxSize().background(VyraColors.Background).statusBarsPadding()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            VyraButton(stringResource(R.string.btn_back), leave)
            Text(stringResource(R.string.masks_title), color = VyraColors.TextPrimary, fontSize = 16.sp)
        }

        val masks = st.masks
        if (image == null || features == null || preview == null) {
            Text(
                stringResource(R.string.masks_need_detection), color = VyraColors.TextMuted,
                modifier = Modifier.padding(16.dp)
            )
        } else if (masks == null) {
            Box(Modifier.weight(1f).fillMaxWidth().padding(16.dp)) {
                Text(
                    st.busy?.asString() ?: st.failure?.asString() ?: "",
                    color = if (st.failure != null) VyraColors.ErrorText else VyraColors.TextMuted
                )
            }
            if (st.failure != null) {
                VyraButton(
                    stringResource(R.string.btn_retry_masks), { editor.rebuildFromDetection(image, features) },
                    Modifier.padding(16.dp)
                )
            }
        } else {
            MaskCanvas(preview, masks, st, editor, Modifier.weight(1f).fillMaxWidth())
            Column(
                Modifier.fillMaxWidth().heightIn(max = 300.dp).verticalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Controls(image, features, masks, st, editor)
                if (confirmLeave && st.dirty) {
                    Text(stringResource(R.string.masks_unsaved_leave), color = VyraColors.AccentText, fontSize = 12.sp)
                }
            }
        }
    }
}

@Composable
private fun Controls(
    image: com.vyra.eyetransfer.domain.models.SourceImage,
    features: com.vyra.eyetransfer.domain.analysis.FaceFeatures,
    masks: MaskSet,
    st: MaskEditorUiState,
    vm: MaskEditorViewModel
) {
    val enabled = st.busy == null
    val history = st.history

    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (id in RegionId.entries) {
            VyraButton(stringResource(regionLabel(id)), { vm.selectRegion(id) }, primary = st.selected == id, enabled = enabled)
        }
    }
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        VyraButton(stringResource(R.string.tool_move), { vm.selectTool(EditTool.MOVE) }, primary = st.tool == EditTool.MOVE, enabled = enabled)
        VyraButton(stringResource(R.string.tool_scale), { vm.selectTool(EditTool.SCALE) }, primary = st.tool == EditTool.SCALE, enabled = enabled)
        VyraButton(stringResource(R.string.tool_reshape), { vm.selectTool(EditTool.RESHAPE) }, primary = st.tool == EditTool.RESHAPE, enabled = enabled)
    }
    Text(stringResource(toolHint(st.tool)), color = VyraColors.TextMuted, fontSize = 12.sp)

    if (st.selected.kind == RegionKind.EYE) {
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            VyraButton(stringResource(R.string.target_outline), { vm.selectTarget(EditTarget.SHAPE) }, primary = st.target == EditTarget.SHAPE, enabled = enabled)
            VyraButton(stringResource(R.string.target_iris), { vm.selectTarget(EditTarget.IRIS) }, primary = st.target == EditTarget.IRIS, enabled = enabled && st.tool != EditTool.RESHAPE)
            VyraButton(stringResource(R.string.target_pupil), { vm.selectTarget(EditTarget.PUPIL) }, primary = st.target == EditTarget.PUPIL, enabled = enabled && st.tool != EditTool.RESHAPE)
        }
        val eye = masks.eye(st.selected)
        Text(
            stringResource(
                when (eye.pupilSource) {
                    PupilSource.MEASURED -> R.string.pupil_measured
                    PupilSource.ASSUMED_RATIO -> R.string.pupil_assumed
                    PupilSource.MANUAL -> R.string.pupil_manual
                }
            ),
            color = VyraColors.TextMuted, fontSize = 12.sp
        )
        ParamSlider(R.string.param_lid_band, eye.params.lidBandRatio, EyeLayerParams.MIN_LID_BAND..EyeLayerParams.MAX_LID_BAND, enabled,
            { vm.setParams(lidBand = it, commit = false) }, { vm.setParams(commit = true) })
        ParamSlider(R.string.param_surround, eye.params.surroundRatio, EyeLayerParams.MIN_SURROUND..EyeLayerParams.MAX_SURROUND, enabled,
            { vm.setParams(surround = it, commit = false) }, { vm.setParams(commit = true) })
        ParamSlider(R.string.param_softness, eye.params.edgeSoftnessPx, EyeLayerParams.MIN_SOFTNESS..EyeLayerParams.MAX_SOFTNESS, enabled,
            { vm.setParams(softness = it, commit = false) }, { vm.setParams(commit = true) })
    }

    if (st.tool == EditTool.RESHAPE) {
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            VyraButton(
                stringResource(if (st.softRadius > 0) R.string.reshape_soft else R.string.reshape_hard),
                { vm.setSoftRadius(if (st.softRadius > 0) 0 else 2) }, enabled = enabled
            )
            VyraButton(stringResource(R.string.btn_add_point), vm::addPoint, enabled = enabled && st.selectedPoint != null)
            VyraButton(stringResource(R.string.btn_remove_point), vm::removePoint, enabled = enabled && st.selectedPoint != null)
        }
    }

    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        VyraButton(stringResource(R.string.btn_undo), vm::undo, enabled = enabled && history?.canUndo == true)
        VyraButton(stringResource(R.string.btn_redo), vm::redo, enabled = enabled && history?.canRedo == true)
        VyraButton(
            stringResource(if (st.preview != null) R.string.btn_hide_mask_preview else R.string.btn_mask_preview),
            { if (st.preview != null) vm.hidePreview() else vm.showPreview() }, enabled = enabled
        )
        VyraButton(stringResource(R.string.btn_reset_region), vm::resetSelectedRegion, enabled = enabled && masks.isEdited(st.selected))
        VyraButton(stringResource(R.string.btn_rebuild_masks), { vm.rebuildFromDetection(image, features) }, enabled = enabled)
    }
    VyraButton(stringResource(R.string.btn_save_masks), { vm.save(image) }, Modifier.fillMaxWidth(), enabled = enabled && st.dirty, primary = true)

    Column(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
        st.busy?.let { Text(it.asString(), color = VyraColors.TextMuted, fontSize = 12.sp) }
        st.failure?.let { ErrorRow(it.asString(), vm::dismissMessage) }
        st.message?.let { Text(it.asString(), color = VyraColors.AccentText, fontSize = 12.sp) }
        if (!st.dirty && st.savedSnapshot != null) {
            Text(stringResource(R.string.masks_saved_state), color = VyraColors.TextMuted, fontSize = 12.sp)
        }
        masks.warnings.forEach {
            Text(stringResource(maskWarningRes(it)), color = VyraColors.TextMuted, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
        }
        Text(stringResource(R.string.masks_legend), color = VyraColors.TextMuted, fontSize = 11.sp, modifier = Modifier.padding(top = 6.dp))
    }
}

@Composable
private fun ParamSlider(
    label: Int, value: Float, range: ClosedFloatingPointRange<Float>, enabled: Boolean,
    onChange: (Float) -> Unit, onFinished: () -> Unit
) {
    Column {
        Text(stringResource(label, value), color = VyraColors.TextMuted, fontSize = 12.sp)
        Slider(value = value.coerceIn(range.start, range.endInclusive), onValueChange = onChange, valueRange = range,
            onValueChangeFinished = onFinished, enabled = enabled)
    }
}

private enum class DragKind { NONE, EDIT, POINT }

@Composable
private fun MaskCanvas(preview: PreviewState, masks: MaskSet, st: MaskEditorUiState, vm: MaskEditorViewModel, modifier: Modifier) {
    var scale by remember(preview.bitmap) { mutableFloatStateOf(1f) }
    var offset by remember(preview.bitmap) { mutableStateOf(Offset.Zero) }
    var box by remember { mutableStateOf(IntSize.Zero) }
    val density = LocalDensity.current.density
    val latestMasks by rememberUpdatedState(masks)
    val latestState by rememberUpdatedState(st)

    fun transform(): ViewTransform? {
        if (box.width <= 0 || box.height <= 0) return null
        return ViewTransform(
            latestMasks.imageWidth, latestMasks.imageHeight, box.width.toFloat(), box.height.toFloat(), scale, offset.x, offset.y
        )
    }

    fun clampOffset(o: Offset, s: Float): Offset {
        val mx = box.width * (s - 1f) / 2f
        val my = box.height * (s - 1f) / 2f
        return Offset(o.x.coerceIn(-mx, mx), o.y.coerceIn(-my, my))
    }

    Box(
        modifier
            .clipToBounds()
            .onSizeChanged { box = it }
            .pointerInput(preview.bitmap) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val state0 = latestState
                    val masks0 = latestMasks
                    var kind = if (state0.tool == EditTool.RESHAPE) DragKind.NONE else DragKind.EDIT
                    var pointIndex = -1
                    var grab = Offset.Zero
                    val t0 = transform()
                    if (state0.tool == EditTool.RESHAPE && t0 != null) {
                        val pts = masks0.outline(state0.selected).points
                        var best = Float.MAX_VALUE
                        for ((i, sp) in pts.withIndex()) {
                            val v = t0.toView(sp.p.x, sp.p.y)
                            val d = hypot(v.x - down.position.x, v.y - down.position.y)
                            if (d < best) { best = d; pointIndex = i }
                        }
                        if (pointIndex >= 0 && best <= HIT_RADIUS_DP * density) {
                            kind = DragKind.POINT
                            val sp = pts[pointIndex].p
                            val n = t0.toImage(down.position.x, down.position.y)
                            grab = Offset(sp.x - n.x, sp.y - n.y)
                            vm.selectPoint(pointIndex)
                        } else {
                            pointIndex = -1
                        }
                    }
                    var multi = false
                    var began = false
                    // Edits start only after the finger left the touch slop: a tap, a jitter or the first
                    // moments of a two-finger pinch must not change the masks.
                    val slop = viewConfiguration.touchSlop
                    var armed = false
                    var origin = down.position
                    do {
                        val event = awaitPointerEvent()
                        val pressed = event.changes.count { it.pressed }
                        if (pressed >= 2) {
                            if (began) { vm.endGesture(); began = false }
                            multi = true
                            val s = (scale * event.calculateZoom()).coerceIn(1f, MAX_SCALE)
                            scale = s
                            offset = clampOffset(offset + event.calculatePan(), s)
                            event.changes.forEach { if (it.positionChanged()) it.consume() }
                        } else if (!multi) {
                            val c = event.changes.firstOrNull { it.id == down.id } ?: event.changes.first()
                            val t = transform()
                            if (t != null) {
                                if (!armed && GestureMapping.passedSlop(down.position.x, down.position.y, c.position.x, c.position.y, slop)) {
                                    armed = true
                                    origin = c.position // travel is measured from here, so the mask does not jump by the slop
                                }
                                if (armed && c.positionChanged()) {
                                    // Every call passes TOTAL travel since the gesture began (see GestureMapping).
                                    val travelX = c.position.x - origin.x
                                    val travelY = c.position.y - origin.y
                                    when {
                                        kind == DragKind.POINT -> {
                                            if (!began) { began = true; vm.beginGesture() }
                                            val n = t.toImage(c.position.x, c.position.y)
                                            vm.dragPoint(pointIndex, Pt(n.x + grab.x, n.y + grab.y))
                                        }
                                        kind == DragKind.EDIT && latestState.tool == EditTool.MOVE -> {
                                            if (!began) { began = true; vm.beginGesture() }
                                            vm.dragTranslateTo(
                                                GestureMapping.viewToImageDelta(travelX, t.pixelSize),
                                                GestureMapping.viewToImageDelta(travelY, t.pixelSize)
                                            )
                                        }
                                        kind == DragKind.EDIT && latestState.tool == EditTool.SCALE -> {
                                            if (!began) { began = true; vm.beginGesture() }
                                            val k = GestureMapping.SCALE_DP_PER_DOUBLING * density
                                            vm.dragScaleTo(GestureMapping.scaleFactor(travelX, k), GestureMapping.scaleFactor(travelY, k))
                                        }
                                        else -> { // reshape without a handle under the finger: pan the view
                                            offset = clampOffset(offset + c.positionChange(), scale)
                                        }
                                    }
                                    c.consume()
                                }
                            }
                        }
                    } while (event.changes.any { it.pressed })
                    if (began) vm.endGesture()
                }
            }
    ) {
        Image(
            bitmap = preview.bitmap,
            contentDescription = stringResource(R.string.masks_canvas_description),
            contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxSize().graphicsLayer {
                scaleX = scale; scaleY = scale; translationX = offset.x; translationY = offset.y
            }
        )
        Canvas(Modifier.fillMaxSize()) {
            val t = transform() ?: return@Canvas
            drawMasks(latestMasks, latestState, t, density)
        }
    }
}

private const val HIT_RADIUS_DP = 32f
private const val MAX_SCALE = 10f

private val RegionColors = mapOf(
    RegionId.LEFT_EYE to Color(0xFF00E5FF), RegionId.RIGHT_EYE to Color(0xFF00E5FF),
    RegionId.LEFT_BROW to Color(0xFFFFAB40), RegionId.RIGHT_BROW to Color(0xFFFFAB40),
    RegionId.NOSE_BRIDGE to Color(0xFFB388FF)
)

private fun DrawScope.drawMasks(masks: MaskSet, st: MaskEditorUiState, t: ViewTransform, density: Float) {
    fun v(p: Pt): Offset {
        val n = t.toView(p.x, p.y)
        return Offset(n.x, n.y)
    }

    st.preview?.let { p ->
        val tl = v(Pt(p.rect.left.toFloat(), p.rect.top.toFloat()))
        val br = v(Pt(p.rect.right.toFloat(), p.rect.bottom.toFloat()))
        drawImage(
            image = p.bitmap,
            srcOffset = IntOffset.Zero,
            srcSize = IntSize(p.bitmap.width, p.bitmap.height),
            dstOffset = IntOffset(tl.x.roundToInt(), tl.y.roundToInt()),
            dstSize = IntSize((br.x - tl.x).roundToInt().coerceAtLeast(1), (br.y - tl.y).roundToInt().coerceAtLeast(1))
        )
    }

    for (id in RegionId.entries) {
        val selected = id == st.selected
        val base = RegionColors.getValue(id)
        val color = if (selected) base else base.copy(alpha = 0.55f)
        val poly = Geometry.sampleClosed(masks.outline(id).points)
        val path = Path()
        poly.forEachIndexed { i, p -> val o = v(p); if (i == 0) path.moveTo(o.x, o.y) else path.lineTo(o.x, o.y) }
        path.close()
        drawPath(path, color, style = Stroke(width = (if (selected) 2.5f else 1.5f) * density))
        if (id.kind == RegionKind.EYE) {
            val eye = masks.eye(id)
            val irisStyle = if (selected && st.target == EditTarget.IRIS) 3f else 1.5f
            val pupilStyle = if (selected && st.target == EditTarget.PUPIL) 3f else 1.5f
            drawCircle(Color(0xFF69F0AE), eye.iris.radius * t.pixelSize, v(eye.iris.center), style = Stroke(irisStyle * density))
            drawCircle(Color(0xFFFF5252), eye.pupil.radius * t.pixelSize, v(eye.pupil.center), style = Stroke(pupilStyle * density))
        }
    }

    if (st.tool == EditTool.RESHAPE) {
        masks.outline(st.selected).points.forEachIndexed { i, sp ->
            val chosen = i == st.selectedPoint
            val o = v(sp.p)
            drawCircle(
                if (sp.sharp) Color(0xFFFF4081) else Color.White,
                (if (chosen) 7f else 4.5f) * density, o, style = Fill
            )
            if (chosen) drawCircle(Color.Black, 7f * density, o, style = Stroke(1.5f * density))
        }
    }
}

private fun regionLabel(id: RegionId): Int = when (id) {
    RegionId.LEFT_EYE -> R.string.region_left_eye
    RegionId.RIGHT_EYE -> R.string.region_right_eye
    RegionId.LEFT_BROW -> R.string.region_left_brow
    RegionId.RIGHT_BROW -> R.string.region_right_brow
    RegionId.NOSE_BRIDGE -> R.string.region_nose_bridge
}

private fun toolHint(tool: EditTool): Int = when (tool) {
    EditTool.MOVE -> R.string.hint_move
    EditTool.SCALE -> R.string.hint_scale
    EditTool.RESHAPE -> R.string.hint_reshape
}

private fun maskWarningRes(w: MaskWarning): Int = when (w) {
    MaskWarning.PUPIL_NOT_MEASURED -> R.string.warn_mask_pupil
    MaskWarning.EYE_PARTLY_CLOSED -> R.string.warn_mask_eye_closed
    MaskWarning.REGION_CLIPPED_TO_IMAGE -> R.string.warn_mask_clipped
}
