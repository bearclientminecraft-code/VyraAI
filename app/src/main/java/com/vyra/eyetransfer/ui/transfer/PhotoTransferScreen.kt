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
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.vyra.eyetransfer.R
import com.vyra.eyetransfer.data.transfer.GalleryExporter
import com.vyra.eyetransfer.domain.analysis.EyeSide
import com.vyra.eyetransfer.domain.transfer.EyeRenderReport
import com.vyra.eyetransfer.domain.transfer.TextureAction
import com.vyra.eyetransfer.domain.transfer.TransferParams
import com.vyra.eyetransfer.domain.transfer.WarpModel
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
import java.util.Locale

/**
 * Photo Eye Transfer: two independent imports (Reference, Target), processing options, run button,
 * result with before/after comparison, re-processing and saving to the gallery.
 * The photo slots are the same activity-scoped instances as on Home (same keys), so a photo chosen
 * in one place is the same photo in the other; each slot keeps its own storage directory.
 */
@Composable
fun PhotoTransferScreen(scrollState: ScrollState) {
    val app = LocalContext.current.applicationContext as Application
    val context = LocalContext.current
    val reference: SourceViewModel = viewModel(key = "reference_photo", factory = remember { PhotoViewModelFactory(app, PhotoSlot.REFERENCE) })
    val target: SourceViewModel = viewModel(key = "target_photo", factory = remember { PhotoViewModelFactory(app, PhotoSlot.TARGET) })
    val vm: PhotoTransferViewModel = viewModel(key = "photo_transfer", factory = remember { PhotoTransferViewModelFactory(app) })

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
        ) {
            permission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        } else {
            vm.saveToGallery()
        }
    }

    val bothSelected = refState.image != null && tgtState.image != null
    val inputsBusy = refState.isLoading || tgtState.isLoading
    val canRun = bothSelected && !inputsBusy && !state.isProcessing

    Box(Modifier.fillMaxSize().background(VyraColors.Background).statusBarsPadding(), contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier.widthIn(max = 640.dp).fillMaxWidth().verticalScroll(scrollState).padding(horizontal = 16.dp, vertical = 20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            AppHeader(R.string.transfer_tagline)

            ImportSlot(PhotoSlot.REFERENCE, reference, R.string.transfer_reference_hint, locked = state.isProcessing)
            ImportSlot(PhotoSlot.TARGET, target, R.string.transfer_target_hint, locked = state.isProcessing)

            Panel(stringResource(R.string.transfer_card_options)) {
                Text(
                    stringResource(R.string.transfer_strength, (state.params.strength * 100).toInt()),
                    color = VyraColors.TextPrimary, fontSize = 13.sp
                )
                Slider(
                    value = state.params.strength, onValueChange = vm::setStrength,
                    valueRange = TransferParams.MIN_STRENGTH..1f, enabled = !state.isProcessing,
                    colors = SliderDefaults.colors(thumbColor = VyraColors.Accent, activeTrackColor = VyraColors.Accent)
                )
                SwitchRow(R.string.transfer_match_color, state.params.matchColor, !state.isProcessing, vm::setMatchColor)
                SwitchRow(R.string.transfer_match_texture, state.params.matchTexture, !state.isProcessing, vm::setMatchTexture)
            }

            Panel(stringResource(R.string.transfer_card_process)) {
                VyraButton(
                    stringResource(if (state.result != null) R.string.transfer_btn_reprocess else R.string.transfer_btn_process),
                    { vm.process(refState.image, tgtState.image) },
                    Modifier.fillMaxWidth(), enabled = canRun, primary = true
                )
                if (!bothSelected) {
                    Text(
                        stringResource(R.string.transfer_need_both_hint), color = VyraColors.TextMuted, fontSize = 12.sp,
                        modifier = Modifier.padding(top = 6.dp)
                    )
                }
                if (state.isProcessing) {
                    Spacer(Modifier.height(8.dp))
                    VyraButton(stringResource(R.string.transfer_btn_cancel), vm::cancel, Modifier.fillMaxWidth())
                }
                state.error?.let { ErrorRow(it.asString(), vm::dismissError) }
            }

            ResultPanel(state, onReprocess = { vm.process(refState.image, tgtState.image) }, canRun = canRun, onSave = save, onDismissSaved = vm::dismissSaved)
        }
    }
}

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
private fun SwitchRow(label: Int, checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(label), color = VyraColors.TextPrimary, fontSize = 13.sp, modifier = Modifier.weight(1f))
        Switch(
            checked = checked, onCheckedChange = onChange, enabled = enabled,
            colors = SwitchDefaults.colors(checkedTrackColor = VyraColors.Accent)
        )
    }
}

@Composable
private fun ResultPanel(state: TransferUiState, onReprocess: () -> Unit, canRun: Boolean, onSave: () -> Unit, onDismissSaved: () -> Unit) {
    val result = state.result
    var mode by rememberSaveable { mutableStateOf(true) } // true = compare, false = result only (zoomable)
    Panel(stringResource(R.string.transfer_card_result)) {
        if (result == null) {
            MediaFrame(loadingMessage = state.stage?.asString(), dimWhenLoading = false) {
                if (state.stage == null) {
                    Text(
                        stringResource(R.string.transfer_result_empty), color = VyraColors.TextMuted,
                        textAlign = TextAlign.Center, modifier = Modifier.padding(16.dp)
                    )
                }
            }
            return@Panel
        }
        if (state.isProcessing) {
            MediaFrame(loadingMessage = state.stage?.asString(), dimWhenLoading = true) {
                ZoomableImage(result.after, stringResource(R.string.transfer_result_description), Modifier.fillMaxSize())
            }
        } else if (mode) {
            BeforeAfterCompare(result.before, result.after)
        } else {
            MediaFrame(loadingMessage = null, dimWhenLoading = false) {
                ZoomableImage(result.after, stringResource(R.string.transfer_result_description), Modifier.fillMaxSize())
            }
        }
        Spacer(Modifier.height(8.dp))
        VyraButton(
            stringResource(if (mode) R.string.transfer_btn_show_result else R.string.transfer_btn_show_compare),
            { mode = !mode }, Modifier.fillMaxWidth(), enabled = !state.isProcessing
        )
        if (state.resultIsOutdated) {
            Text(
                stringResource(R.string.transfer_result_outdated), color = VyraColors.AccentText, fontSize = 12.sp,
                modifier = Modifier.padding(top = 6.dp)
            )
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
        InfoRow(stringResource(R.string.transfer_info_output), stringResource(R.string.info_dimensions_video_value, result.width, result.height))
        InfoRow(
            stringResource(R.string.transfer_info_alignment),
            stringResource(
                R.string.transfer_info_alignment_value,
                String.format(Locale.getDefault(), "%.1f", result.faceRotationDegrees),
                String.format(Locale.getDefault(), "%.2f", result.faceScale)
            )
        )
        for (eye in result.eyes.sortedBy { it.side }) EyeReportRow(eye)
        Text(
            stringResource(R.string.transfer_originals_note), color = VyraColors.TextMuted, fontSize = 12.sp,
            modifier = Modifier.padding(top = 6.dp)
        )
    }
}

@Composable
private fun EyeReportRow(r: EyeRenderReport) {
    val model = stringResource(
        when (r.model) {
            WarpModel.THIN_PLATE_SPLINE -> R.string.transfer_model_tps
            WarpModel.SMOOTHED_SPLINE -> R.string.transfer_model_smoothed
            WarpModel.AFFINE -> R.string.transfer_model_affine
        }
    )
    val texture = stringResource(
        when (r.textureAction) {
            TextureAction.NONE -> R.string.transfer_texture_none
            TextureAction.SOFTENED -> R.string.transfer_texture_softened
            TextureAction.GRAIN_ADDED -> R.string.transfer_texture_grain
        }
    )
    InfoRow(
        stringResource(if (r.side == EyeSide.LEFT) R.string.info_left_eye else R.string.info_right_eye),
        stringResource(
            R.string.transfer_info_eye_value, model,
            String.format(Locale.getDefault(), "%.2f", r.scale),
            String.format(Locale.getDefault(), "%.1f", r.rotationDegrees),
            r.changedPixels, texture
        )
    )
}
