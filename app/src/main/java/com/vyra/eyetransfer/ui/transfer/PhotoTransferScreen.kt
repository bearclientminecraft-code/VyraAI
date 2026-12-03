package com.vyra.eyetransfer.ui.transfer

import android.Manifest
import android.app.Application
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.vyra.eyetransfer.R
import com.vyra.eyetransfer.data.transfer.GalleryExporter
import com.vyra.eyetransfer.domain.analysis.EyeSide
import com.vyra.eyetransfer.domain.eyeshape.EyeAdjustments
import com.vyra.eyetransfer.domain.eyeshape.EyeShapeComposer
import com.vyra.eyetransfer.domain.eyeshape.GazeMode
import com.vyra.eyetransfer.domain.eyeshape.TransferMode
import com.vyra.eyetransfer.domain.transfer.TransferParams
import com.vyra.eyetransfer.ui.asString
import com.vyra.eyetransfer.ui.components.AppHeader
import com.vyra.eyetransfer.ui.components.ErrorRow
import com.vyra.eyetransfer.ui.components.InfoRow
import com.vyra.eyetransfer.ui.components.MediaActions
import com.vyra.eyetransfer.ui.components.MediaFrame
import com.vyra.eyetransfer.ui.components.Panel
import com.vyra.eyetransfer.ui.components.VyraButton
import com.vyra.eyetransfer.ui.components.ZoomableImage
import com.vyra.eyetransfer.ui.screens.PhotoSlot
import com.vyra.eyetransfer.ui.screens.PhotoViewModelFactory
import com.vyra.eyetransfer.ui.screens.SourceViewModel
import com.vyra.eyetransfer.ui.theme.VyraColors

@Composable
fun rememberTransferViewModels(): Triple<SourceViewModel, SourceViewModel, PhotoTransferViewModel> {
    val app = LocalContext.current.applicationContext as Application
    val reference: SourceViewModel = viewModel(key = "reference_photo", factory = remember { PhotoViewModelFactory(app, PhotoSlot.REFERENCE) })
    val target: SourceViewModel = viewModel(key = "target_photo", factory = remember { PhotoViewModelFactory(app, PhotoSlot.TARGET) })
    val vm: PhotoTransferViewModel = viewModel(key = "photo_transfer", factory = remember { PhotoTransferViewModelFactory(app) })
    return Triple(reference, target, vm)
}

/**
 * Eye transfer: two independent imports, automatic analysis, mode / gaze / canthal tilt / manual
 * adjustments, processing with live updates, result with before/after, reprocessing and saving.
 */
@Composable
fun PhotoTransferScreen(scrollState: ScrollState, onOpenAnalysis: () -> Unit) {
    val context = LocalContext.current
    val (reference, target, vm) = rememberTransferViewModels()
    val refState by reference.state.collectAsStateWithLifecycle()
    val tgtState by target.state.collectAsStateWithLifecycle()
    val state by vm.state.collectAsStateWithLifecycle()

    LaunchedEffect(refState.image, tgtState.image) { vm.onInputsChanged(refState.image, tgtState.image) }

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) vm.saveToGallery() else vm.onGalleryPermissionDenied()
    }
    val save = {
        if (GalleryExporter.needsLegacyPermission &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
        ) permission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE) else vm.saveToGallery()
    }

    val bothSelected = refState.image != null && tgtState.image != null
    val busy = refState.isLoading || tgtState.isLoading || state.isSaving
    val canRun = bothSelected && !busy && !state.isProcessing
    val s = state.settings
    val adj = s.adjustments
    val editable = !state.isSaving

    Box(Modifier.fillMaxSize().background(VyraColors.Background).statusBarsPadding(), contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier.widthIn(max = 640.dp).fillMaxWidth().verticalScroll(scrollState).padding(horizontal = 16.dp, vertical = 20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            AppHeader(R.string.transfer_tagline)
            ImportSlot(PhotoSlot.REFERENCE, reference, R.string.transfer_reference_hint, locked = state.isProcessing || state.isSaving)
            ImportSlot(PhotoSlot.TARGET, target, R.string.transfer_target_hint, locked = state.isProcessing || state.isSaving)

            Panel(stringResource(R.string.transfer_card_analysis)) {
                AnalysisSummary(R.string.an_reference, state.reference)
                AnalysisSummary(R.string.an_target, state.target)
                Spacer(Modifier.height(8.dp))
                VyraButton(stringResource(R.string.transfer_btn_open_analysis), onOpenAnalysis, Modifier.fillMaxWidth())
            }

            Panel(stringResource(R.string.transfer_card_mode)) {
                ChoiceRow(
                    listOf(R.string.transfer_mode_shape, R.string.transfer_mode_appearance),
                    if (s.mode == TransferMode.SHAPE) 0 else 1, editable
                ) { vm.setMode(if (it == 0) TransferMode.SHAPE else TransferMode.SHAPE_AND_APPEARANCE) }
                Text(
                    stringResource(if (s.mode == TransferMode.SHAPE) R.string.transfer_mode_shape_hint else R.string.transfer_mode_appearance_hint),
                    color = VyraColors.TextMuted, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp)
                )
            }

            Panel(stringResource(R.string.transfer_card_gaze)) {
                ChoiceRow(
                    listOf(R.string.gaze_center, R.string.gaze_preserve_target, R.string.gaze_preserve_reference),
                    s.gaze.ordinal, editable
                ) { vm.setGaze(GazeMode.entries[it]) }
                Text(stringResource(R.string.transfer_gaze_hint), color = VyraColors.TextMuted, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
            }

            TiltPanel(state, editable, vm)

            Panel(stringResource(R.string.transfer_card_adjust)) {
                AdjustSlider(R.string.adj_shape_strength, Fmt.pct(adj.shapeStrength * 100.0), adj.shapeStrength, 0f..1f, editable) { v -> vm.setAdjustments { it.copy(shapeStrength = v) } }
                AdjustSlider(R.string.adj_width, Fmt.signedPct(adj.widthPercent), adj.widthPercent, EyeAdjustments.WIDTH_RANGE, editable) { v -> vm.setAdjustments { it.copy(widthPercent = v) } }
                AdjustSlider(R.string.adj_height, Fmt.signedPct(adj.heightPercent), adj.heightPercent, EyeAdjustments.HEIGHT_RANGE, editable) { v -> vm.setAdjustments { it.copy(heightPercent = v) } }
                AdjustSlider(R.string.adj_spacing, Fmt.signedPct(adj.spacingPercent), adj.spacingPercent, EyeAdjustments.SPACING_RANGE, editable) { v -> vm.setAdjustments { it.copy(spacingPercent = v) } }
                AdjustSlider(R.string.adj_upper_lid, Fmt.signed(adj.upperLidShape), adj.upperLidShape, EyeAdjustments.LID_RANGE, editable) { v -> vm.setAdjustments { it.copy(upperLidShape = v) } }
                AdjustSlider(R.string.adj_lower_lid, Fmt.signed(adj.lowerLidShape), adj.lowerLidShape, EyeAdjustments.LID_RANGE, editable) { v -> vm.setAdjustments { it.copy(lowerLidShape = v) } }
                AdjustSlider(R.string.adj_iris_x, Fmt.signed(adj.irisOffsetX), adj.irisOffsetX, EyeAdjustments.IRIS_OFFSET_RANGE, editable) { v -> vm.setAdjustments { it.copy(irisOffsetX = v) } }
                AdjustSlider(R.string.adj_iris_y, Fmt.signed(adj.irisOffsetY), adj.irisOffsetY, EyeAdjustments.IRIS_OFFSET_RANGE, editable) { v -> vm.setAdjustments { it.copy(irisOffsetY = v) } }
                AdjustSlider(R.string.adj_iris_size, Fmt.signedPct(adj.irisSizePercent), adj.irisSizePercent, EyeAdjustments.IRIS_SIZE_RANGE, editable) { v -> vm.setAdjustments { it.copy(irisSizePercent = v) } }
                AdjustSlider(R.string.adj_symmetry, Fmt.pct(adj.symmetry * 100.0), adj.symmetry, 0f..1f, editable) { v -> vm.setAdjustments { it.copy(symmetry = v) } }
                Spacer(Modifier.height(6.dp))
                VyraButton(stringResource(R.string.adj_reset), vm::resetAdjustments, Modifier.fillMaxWidth(), enabled = editable && adj != EyeAdjustments())
            }

            if (s.mode == TransferMode.SHAPE_AND_APPEARANCE) {
                Panel(stringResource(R.string.transfer_card_options)) {
                    AdjustSlider(R.string.adj_blend, Fmt.pct(s.appearance.strength * 100.0), s.appearance.strength, TransferParams.MIN_STRENGTH..1f, editable) { v -> vm.setAppearance { it.copy(strength = v) } }
                    SwitchRow(R.string.transfer_match_color, s.appearance.matchColor, editable) { v -> vm.setAppearance { it.copy(matchColor = v) } }
                    SwitchRow(R.string.transfer_match_texture, s.appearance.matchTexture, editable) { v -> vm.setAppearance { it.copy(matchTexture = v) } }
                }
            }

            Panel(stringResource(R.string.transfer_card_process)) {
                VyraButton(
                    stringResource(if (state.result != null) R.string.transfer_btn_reprocess else R.string.transfer_btn_process),
                    vm::process, Modifier.fillMaxWidth(), enabled = canRun, primary = true
                )
                Text(
                    stringResource(if (!bothSelected) R.string.transfer_need_both_hint else R.string.transfer_live_hint),
                    color = VyraColors.TextMuted, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp)
                )
                if (state.isProcessing) {
                    Spacer(Modifier.height(8.dp))
                    VyraButton(stringResource(R.string.transfer_btn_cancel), vm::cancel, Modifier.fillMaxWidth())
                }
                state.error?.let { ErrorRow(it.asString(), vm::dismissError) }
            }

            ResultPanel(state, onReprocess = vm::process, canRun = canRun, onSave = save, onDismissSaved = vm::dismissSaved)
        }
    }
}

@Composable
private fun AnalysisSummary(title: Int, a: PhotoAnalysisUi?) {
    val text = when {
        a == null -> stringResource(R.string.an_not_loaded)
        a.isLoading -> stringResource(R.string.an_analyzing)
        a.error != null -> a.error.asString()
        a.analysis != null -> stringResource(
            R.string.an_summary,
            Fmt.deg(a.analysis.right.canthalTiltDeg), Fmt.deg(a.analysis.left.canthalTiltDeg), Fmt.deg(a.analysis.canthalTiltDeg),
            gazeText(a.analysis.gazeLabel)
        )
        else -> stringResource(R.string.an_not_loaded)
    }
    InfoRow(stringResource(title), text)
}

@Composable
private fun TiltPanel(state: TransferUiState, editable: Boolean, vm: PhotoTransferViewModel) {
    val adj = state.settings.adjustments
    val ref = state.reference?.analysis
    val tgt = state.target?.analysis
    Panel(stringResource(R.string.transfer_card_tilt)) {
        if (ref == null || tgt == null) {
            Text(stringResource(R.string.tilt_waiting), color = VyraColors.TextMuted, fontSize = 12.sp)
        } else {
            val k = adj.shapeStrength.toDouble()
            for (side in listOf(EyeSide.RIGHT, EyeSide.LEFT)) {
                val composed = state.result?.takeIf { it.settings == state.settings }?.composed?.eye(side)
                val r = ref.eye(side).canthalTiltDeg
                val t = tgt.eye(side).canthalTiltDeg
                val auto = composed?.automaticTiltDeg ?: (t + k * (r - t))
                val fin = composed?.finalTiltDeg ?: (auto + adj.tiltOffsetDeg).coerceIn(EyeShapeComposer.MIN_TILT, EyeShapeComposer.MAX_TILT)
                InfoRow(
                    stringResource(if (side == EyeSide.LEFT) R.string.an_left else R.string.an_right),
                    stringResource(R.string.tilt_row, Fmt.deg(r), Fmt.deg(t), Fmt.deg(auto), Fmt.deg(fin), Fmt.deg(fin - t))
                )
            }
            Text(stringResource(R.string.tilt_legend), color = VyraColors.TextMuted, fontSize = 11.sp, modifier = Modifier.padding(top = 2.dp))
        }
        AdjustSlider(
            R.string.adj_tilt,
            if (adj.tiltOffsetDeg == 0f) stringResource(R.string.tilt_neutral) else Fmt.deg(adj.tiltOffsetDeg.toDouble()),
            adj.tiltOffsetDeg, EyeAdjustments.TILT_RANGE, editable
        ) { v -> vm.setAdjustments { it.copy(tiltOffsetDeg = (Math.round(v * 2) / 2f)) } }
        VyraButton(stringResource(R.string.tilt_btn_neutral), { vm.setAdjustments { it.copy(tiltOffsetDeg = 0f) } }, Modifier.fillMaxWidth(), enabled = editable && adj.tiltOffsetDeg != 0f)
        Text(stringResource(R.string.tilt_note), color = VyraColors.TextMuted, fontSize = 11.sp, modifier = Modifier.padding(top = 6.dp))
    }
}

@Composable
fun gazeText(label: com.vyra.eyetransfer.domain.eyeanalysis.GazeLabel): String = stringResource(
    when (label) {
        com.vyra.eyetransfer.domain.eyeanalysis.GazeLabel.CENTER -> R.string.gaze_label_center
        com.vyra.eyetransfer.domain.eyeanalysis.GazeLabel.SUBJECT_LEFT -> R.string.gaze_label_left
        com.vyra.eyetransfer.domain.eyeanalysis.GazeLabel.SUBJECT_RIGHT -> R.string.gaze_label_right
        com.vyra.eyetransfer.domain.eyeanalysis.GazeLabel.UP -> R.string.gaze_label_up
        com.vyra.eyetransfer.domain.eyeanalysis.GazeLabel.DOWN -> R.string.gaze_label_down
    }
)

@Composable
private fun ImportSlot(slot: PhotoSlot, vm: SourceViewModel, hint: Int, locked: Boolean) {
    val state by vm.state.collectAsStateWithLifecycle()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri -> vm.onImagePicked(uri) }
    val img = state.image
    val preview = state.preview
    val loading = state.loadingMessage?.asString()
    Panel(stringResource(slot.title)) {
        Text(stringResource(hint), color = VyraColors.TextMuted, fontSize = 12.sp, modifier = Modifier.padding(bottom = 8.dp))
        MediaFrame(loadingMessage = loading, dimWhenLoading = preview != null) {
            if (preview != null) {
                ZoomableImage(
                    bitmap = preview.bitmap,
                    contentDescription = if (img != null) stringResource(slot.previewDescription, img.width, img.height) else stringResource(slot.title),
                    modifier = Modifier.fillMaxSize()
                )
            } else if (loading == null) {
                Text(stringResource(slot.empty), color = VyraColors.TextMuted, textAlign = TextAlign.Center, modifier = Modifier.padding(16.dp))
            }
        }
        Spacer(Modifier.height(12.dp))
        MediaActions(
            hasMedia = img != null,
            enabled = !state.isLoading && !locked,
            selectLabel = stringResource(slot.select),
            replaceLabel = stringResource(slot.replace),
            removeLabel = stringResource(slot.remove),
            onSelect = { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
            onRemove = vm::removeImage
        )
        if (img != null) {
            Spacer(Modifier.height(6.dp))
            InfoRow(stringResource(R.string.info_file_name), img.displayName)
            InfoRow(stringResource(R.string.info_dimensions), stringResource(R.string.info_dimensions_video_value, img.width, img.height))
        }
        state.error?.let { ErrorRow(it.asString(), vm::dismissError) }
    }
}

@Composable
private fun ResultPanel(state: TransferUiState, onReprocess: () -> Unit, canRun: Boolean, onSave: () -> Unit, onDismissSaved: () -> Unit) {
    val result = state.result
    var compare by rememberSaveable { mutableStateOf(true) }
    Panel(stringResource(R.string.transfer_card_result)) {
        if (result == null) {
            MediaFrame(loadingMessage = state.stage?.asString(), dimWhenLoading = false) {
                if (state.stage == null) {
                    Text(stringResource(R.string.transfer_result_empty), color = VyraColors.TextMuted, textAlign = TextAlign.Center, modifier = Modifier.padding(16.dp))
                }
            }
            return@Panel
        }
        if (state.isProcessing || state.isSaving) {
            MediaFrame(loadingMessage = state.stage?.asString(), dimWhenLoading = true) {
                ZoomableImage(result.after, stringResource(R.string.transfer_result_description), Modifier.fillMaxSize())
            }
        } else if (compare) {
            BeforeAfterCompare(result.before, result.after)
        } else {
            MediaFrame(loadingMessage = null, dimWhenLoading = false) {
                ZoomableImage(result.after, stringResource(R.string.transfer_result_description), Modifier.fillMaxSize())
            }
        }
        Spacer(Modifier.height(8.dp))
        VyraButton(
            stringResource(if (compare) R.string.transfer_btn_show_result else R.string.transfer_btn_show_compare),
            { compare = !compare }, Modifier.fillMaxWidth(), enabled = !state.isProcessing
        )
        if (state.resultIsOutdated && !state.isProcessing) {
            Text(stringResource(R.string.transfer_result_updating), color = VyraColors.AccentText, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            VyraButton(stringResource(R.string.transfer_btn_reprocess), onReprocess, Modifier.weight(1f), enabled = canRun)
            VyraButton(
                stringResource(if (state.isSaving) R.string.transfer_btn_saving else R.string.transfer_btn_save),
                onSave, Modifier.weight(1f), enabled = !state.isSaving && !state.isProcessing, primary = true
            )
        }
        state.savedMessage?.let {
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(it.asString(), color = VyraColors.TextPrimary, fontSize = 13.sp, modifier = Modifier.weight(1f))
                VyraButton(stringResource(R.string.btn_dismiss), onDismissSaved)
            }
        }
        Spacer(Modifier.height(8.dp))
        InfoRow(stringResource(R.string.transfer_info_preview_size), stringResource(R.string.info_dimensions_video_value, result.width, result.height))
        val measured = result.measuredAnalysis
        InfoRow(
            stringResource(R.string.an_final_tilt),
            if (measured != null) stringResource(R.string.an_final_tilt_value, Fmt.deg(measured.right.canthalTiltDeg), Fmt.deg(measured.left.canthalTiltDeg))
            else stringResource(R.string.an_final_not_measured)
        )
        Text(stringResource(R.string.transfer_originals_note), color = VyraColors.TextMuted, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
    }
}
