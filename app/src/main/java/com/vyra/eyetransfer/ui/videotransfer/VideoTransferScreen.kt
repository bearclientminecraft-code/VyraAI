package com.vyra.eyetransfer.ui.videotransfer

import android.Manifest
import android.app.Application
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.vyra.eyetransfer.R
import com.vyra.eyetransfer.core.utilities.Formatting
import com.vyra.eyetransfer.data.transfer.GalleryExporter
import com.vyra.eyetransfer.data.video.ProcessingQuality
import com.vyra.eyetransfer.data.video.TrackingQuality
import com.vyra.eyetransfer.data.video.VideoSuitability
import com.vyra.eyetransfer.domain.eyeshape.EyeAdjustments
import com.vyra.eyetransfer.domain.eyeshape.GazeMode
import com.vyra.eyetransfer.domain.videorender.VideoRenderStats
import com.vyra.eyetransfer.domain.videotransfer.VideoShapeSettings
import com.vyra.eyetransfer.ui.asString
import com.vyra.eyetransfer.ui.components.AppHeader
import com.vyra.eyetransfer.ui.components.ErrorRow
import com.vyra.eyetransfer.ui.components.InfoRow
import com.vyra.eyetransfer.ui.components.MediaActions
import com.vyra.eyetransfer.ui.components.MediaFrame
import com.vyra.eyetransfer.ui.components.Panel
import com.vyra.eyetransfer.ui.components.VyraButton
import com.vyra.eyetransfer.ui.components.ZoomableImage
import com.vyra.eyetransfer.ui.screens.TargetVideoViewModel
import com.vyra.eyetransfer.ui.screens.TargetVideoViewModelFactory
import com.vyra.eyetransfer.ui.theme.VyraColors
import com.vyra.eyetransfer.ui.transfer.AdjustSlider
import com.vyra.eyetransfer.ui.transfer.ChoiceRow
import com.vyra.eyetransfer.ui.transfer.Fmt
import com.vyra.eyetransfer.ui.transfer.SwitchRow
import com.vyra.eyetransfer.ui.transfer.rememberTransferViewModels
import java.util.Locale

/**
 * Video Eye Transfer: Reference photo + Target video, automatic analysis and suitability check,
 * shape settings SHARED with Photo Eye Transfer, preview render (same pipeline, low resolution) with
 * Original / Result / Side by side, export to MP4 with real progress and cancel.
 */
@Composable
fun VideoTransferScreen(scrollState: ScrollState) {
    val context = LocalContext.current
    val app = context.applicationContext as Application
    val (reference, _, photoVm) = rememberTransferViewModels()
    val videoVm: TargetVideoViewModel = viewModel(key = "target_video", factory = remember { TargetVideoViewModelFactory(app) })
    val vm: VideoTransferViewModel = viewModel(key = "video_transfer", factory = remember { VideoTransferViewModelFactory(app) })
    val refState by reference.state.collectAsStateWithLifecycle()
    val vidState by videoVm.state.collectAsStateWithLifecycle()
    val photo by photoVm.state.collectAsStateWithLifecycle()
    val state by vm.state.collectAsStateWithLifecycle()

    LaunchedEffect(refState.image, refState.features, vidState.video) { vm.onInputs(refState.image, refState.features, vidState.video) }

    val shape = VideoShapeSettings(photo.settings.gaze, photo.settings.adjustments)
    val video = vidState.video
    val canRun = refState.image != null && video != null && state.reference != null && !state.busy
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted && video != null) vm.export(shape, video.filePath)
    }
    val export = {
        if (video != null) {
            if (GalleryExporter.needsLegacyPermission &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
            ) permission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE) else vm.export(shape, video.filePath)
        }
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(scrollState).statusBarsPadding().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Column(Modifier.widthIn(max = 720.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            AppHeader(R.string.video_tagline)

            // ---- Reference photo
            val refPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { reference.onImagePicked(it) }
            Panel(stringResource(R.string.video_reference_title)) {
                MediaFrame(loadingMessage = refState.loadingMessage?.asString(), dimWhenLoading = refState.preview != null) {
                    val p = refState.preview
                    if (p != null) ZoomableImage(p.bitmap, stringResource(R.string.video_reference_title), Modifier.fillMaxSize())
                    else Text(stringResource(R.string.video_reference_empty), color = VyraColors.TextMuted, textAlign = TextAlign.Center, modifier = Modifier.padding(16.dp))
                }
                Spacer(Modifier.height(8.dp))
                MediaActions(refState.image != null, !refState.isLoading && !state.busy,
                    stringResource(R.string.video_select_photo), stringResource(R.string.video_replace_photo), stringResource(R.string.video_remove_photo),
                    { refPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }, reference::removeImage)
                state.reference?.let { a ->
                    InfoRow(stringResource(R.string.video_canthal_tilt), "${Fmt.deg(a.canthalTiltDeg)} (L ${Fmt.deg(a.left.canthalTiltDeg)} / R ${Fmt.deg(a.right.canthalTiltDeg)})")
                    InfoRow(stringResource(R.string.video_ref_size), "${Fmt.mm(a.left.widthMm)} x ${Fmt.mm(a.left.heightMm)}, ${Fmt.num(a.left.aspectRatio)}")
                    InfoRow(stringResource(R.string.video_ref_iod), Fmt.mm(a.interocularMm))
                    InfoRow(stringResource(R.string.video_ref_symmetry), Fmt.pct(a.symmetryPercent))
                }
                if (state.referenceFailed) ErrorRow(stringResource(R.string.video_err_reference), vm::dismissError)
                refState.error?.let { ErrorRow(it.asString(), reference::dismissError) }
            }

            // ---- Target video
            val vidPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { videoVm.onVideoPicked(it) }
            Panel(stringResource(R.string.video_target_title)) {
                val sameVideoPreview = video != null && state.preview == null
                if (sameVideoPreview && video != null) {
                    VideoPreview(listOf(video.filePath), video.width.toFloat() / video.height.coerceAtLeast(1), listOf(stringResource(R.string.video_original)))
                } else {
                    MediaFrame(loadingMessage = vidState.loadingMessage?.asString(), dimWhenLoading = vidState.thumbnail != null) {
                        val t = vidState.thumbnail
                        if (t != null) Image(t, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                        else Text(stringResource(R.string.video_target_empty), color = VyraColors.TextMuted, textAlign = TextAlign.Center, modifier = Modifier.padding(16.dp))
                    }
                }
                Spacer(Modifier.height(8.dp))
                MediaActions(video != null, !vidState.isLoading && !state.busy,
                    stringResource(R.string.video_select_video), stringResource(R.string.video_replace_video), stringResource(R.string.video_remove_video),
                    { vidPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly)) }, videoVm::removeVideo)
                if (video != null) {
                    InfoRow(stringResource(R.string.info_file_name), video.displayName)
                    InfoRow(stringResource(R.string.video_duration), Formatting.duration(video.durationMs))
                    InfoRow(stringResource(R.string.info_dimensions), "${video.width} x ${video.height}")
                    state.suitability?.let { InfoRow(stringResource(R.string.video_fps), String.format(Locale.US, "%.2f", it.probe.frameRate)) }
                }
                vidState.error?.let { ErrorRow(it.asString(), videoVm::dismissError) }
            }

            // ---- Status
            Panel(stringResource(R.string.video_status_title)) {
                Text(stringResource(phaseText(state.phase)), color = VyraColors.AccentText, fontSize = 14.sp)
                if (state.busy) {
                    LinearProgressIndicator(progress = { state.progress }, modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp))
                    val st = state.liveStats
                    Text(
                        when (state.task) {
                            VideoTransferUiState.Task.ANALYZE -> stringResource(R.string.video_progress_analyze, (state.progress * 100).toInt())
                            VideoTransferUiState.Task.MODELS -> stringResource(R.string.video_progress_models, state.progressText ?: "")
                            else -> stringResource(R.string.video_progress_frames, st?.framesProcessed ?: 0, (state.progress * 100).toInt())
                        }, color = VyraColors.TextMuted, fontSize = 12.sp
                    )
                    if (state.task == VideoTransferUiState.Task.PREVIEW || state.task == VideoTransferUiState.Task.EXPORT || state.task == VideoTransferUiState.Task.MODELS) {
                        VyraButton(stringResource(R.string.video_cancel), vm::cancel)
                    }
                }
                if (refState.image == null || video == null) Text(stringResource(R.string.video_need_both), color = VyraColors.TextMuted, fontSize = 12.sp)
                state.error?.let { ErrorRow(errorText(it), vm::dismissError) }
            }

            state.suitability?.let { SuitabilityPanel(it) }

            // ---- Settings (shape settings are the Photo Eye Transfer settings)
            Panel(stringResource(R.string.video_settings_title)) {
                val o = state.options
                val editable = !state.busy
                Text(stringResource(R.string.video_quality), color = VyraColors.TextPrimary, fontSize = 13.sp)
                val qualities = listOf(ProcessingQuality.BALANCED, ProcessingQuality.HIGH, ProcessingQuality.ORIGINAL)
                ChoiceRow(listOf(R.string.video_q_balanced, R.string.video_q_high, R.string.video_q_original, R.string.video_q_hint), qualities.indexOf(o.exportQuality), editable) { i ->
                    if (i < 3) vm.setOptions { it.copy(exportQuality = qualities[i]) }
                }
                Text(stringResource(R.string.video_tracking_quality), color = VyraColors.TextPrimary, fontSize = 13.sp)
                ChoiceRow(listOf(R.string.video_t_fast, R.string.video_t_balanced, R.string.video_t_high), o.tracking.ordinal, editable) { i -> vm.setOptions { it.copy(tracking = TrackingQuality.values()[i]) } }
                SwitchRow(R.string.video_occlusion, o.occlusion, editable) { v -> vm.setOptions { it.copy(occlusion = v) } }
                if (o.occlusion && !state.modelsAvailable) {
                    Text(stringResource(R.string.video_models_missing), color = VyraColors.TextMuted, fontSize = 12.sp)
                    VyraButton(stringResource(R.string.video_models_download), vm::downloadModels, enabled = editable)
                }
                AdjustSlider(R.string.video_smoothing, Fmt.pct(o.smoothing * 100.0), o.smoothing, 0f..1f, editable) { v -> vm.setOptions { it.copy(smoothing = v) } }
                Text(stringResource(R.string.video_gaze), color = VyraColors.TextPrimary, fontSize = 13.sp)
                ChoiceRow(listOf(R.string.gaze_center, R.string.gaze_preserve_target, R.string.gaze_preserve_reference), photo.settings.gaze.ordinal, editable) { i -> photoVm.setGaze(GazeMode.values()[i]) }
                val adj = photo.settings.adjustments
                AdjustSlider(R.string.video_tilt, Fmt.deg(adj.tiltOffsetDeg.toDouble()), adj.tiltOffsetDeg, EyeAdjustments.TILT_RANGE, editable) { v -> photoVm.setAdjustments { it.copy(tiltOffsetDeg = v) } }
                AdjustSlider(R.string.adj_shape_strength, Fmt.pct(adj.shapeStrength * 100.0), adj.shapeStrength, 0f..1f, editable) { v -> photoVm.setAdjustments { it.copy(shapeStrength = v) } }
                AdjustSlider(R.string.adj_width, Fmt.signedPct(adj.widthPercent), adj.widthPercent, EyeAdjustments.WIDTH_RANGE, editable) { v -> photoVm.setAdjustments { it.copy(widthPercent = v) } }
                AdjustSlider(R.string.adj_height, Fmt.signedPct(adj.heightPercent), adj.heightPercent, EyeAdjustments.HEIGHT_RANGE, editable) { v -> photoVm.setAdjustments { it.copy(heightPercent = v) } }
                AdjustSlider(R.string.adj_spacing, Fmt.signedPct(adj.spacingPercent), adj.spacingPercent, EyeAdjustments.SPACING_RANGE, editable) { v -> photoVm.setAdjustments { it.copy(spacingPercent = v) } }
                AdjustSlider(R.string.adj_upper_lid, Fmt.signed(adj.upperLidShape), adj.upperLidShape, EyeAdjustments.LID_RANGE, editable) { v -> photoVm.setAdjustments { it.copy(upperLidShape = v) } }
                AdjustSlider(R.string.adj_lower_lid, Fmt.signed(adj.lowerLidShape), adj.lowerLidShape, EyeAdjustments.LID_RANGE, editable) { v -> photoVm.setAdjustments { it.copy(lowerLidShape = v) } }
                AdjustSlider(R.string.adj_iris_size, Fmt.signedPct(adj.irisSizePercent), adj.irisSizePercent, EyeAdjustments.IRIS_SIZE_RANGE, editable) { v -> photoVm.setAdjustments { it.copy(irisSizePercent = v) } }
                AdjustSlider(R.string.adj_iris_x, Fmt.signed(adj.irisOffsetX), adj.irisOffsetX, EyeAdjustments.IRIS_OFFSET_RANGE, editable) { v -> photoVm.setAdjustments { it.copy(irisOffsetX = v) } }
                AdjustSlider(R.string.adj_iris_y, Fmt.signed(adj.irisOffsetY), adj.irisOffsetY, EyeAdjustments.IRIS_OFFSET_RANGE, editable) { v -> photoVm.setAdjustments { it.copy(irisOffsetY = v) } }
                AdjustSlider(R.string.adj_symmetry, Fmt.pct(adj.symmetry * 100.0), adj.symmetry, 0f..1f, editable) { v -> photoVm.setAdjustments { it.copy(symmetry = v) } }
                Text(stringResource(R.string.video_shared_settings), color = VyraColors.TextMuted, fontSize = 12.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    VyraButton(stringResource(R.string.video_reset), {
                        photoVm.resetAdjustments(); photoVm.setGaze(GazeMode.CENTER); vm.setOptions { VideoOptions() }
                    }, Modifier.weight(1f), enabled = editable)
                }
            }

            // ---- Preview
            Panel(stringResource(R.string.video_preview_title)) {
                Text(stringResource(R.string.video_preview_hint), color = VyraColors.TextMuted, fontSize = 12.sp)
                val p = state.preview
                val outdated = p != null && (p.shape != shape || p.options.occlusion != state.options.occlusion || p.options.smoothing != state.options.smoothing || p.options.tracking != state.options.tracking)
                if (outdated) Text(stringResource(R.string.video_preview_outdated), color = VyraColors.AccentText, fontSize = 12.sp)
                VyraButton(stringResource(if (p == null) R.string.video_preview_make else R.string.video_preview_update), { video?.let { vm.renderPreview(shape, it.filePath) } }, Modifier.fillMaxWidth(), enabled = canRun, primary = p == null || outdated)
                if (p != null && video != null) {
                    var mode by rememberSaveable { mutableIntStateOf(2) }
                    ChoiceRow(listOf(R.string.video_original, R.string.video_result, R.string.video_side_by_side), mode, true) { mode = it }
                    val aspect = p.width.toFloat() / p.height.coerceAtLeast(1)
                    val orig = stringResource(R.string.video_original); val res = stringResource(R.string.video_result)
                    when (mode) {
                        0 -> VideoPreview(listOf(video.filePath), aspect, listOf(orig))
                        1 -> VideoPreview(listOf(p.file.absolutePath), aspect, listOf(res))
                        else -> VideoPreview(listOf(video.filePath, p.file.absolutePath), aspect, listOf(orig, res))
                    }
                    StatsBlock(p.stats, p.occlusionUsed)
                }
            }

            // ---- Export
            Panel(stringResource(R.string.video_export_title)) {
                Text(stringResource(R.string.video_export_hint), color = VyraColors.TextMuted, fontSize = 12.sp)
                VyraButton(stringResource(R.string.video_export), export, Modifier.fillMaxWidth(), enabled = canRun, primary = true)
                state.export?.let { e ->
                    if (state.savedToGallery) Text(stringResource(R.string.video_export_done, e.width, e.height), color = VyraColors.AccentText, fontSize = 13.sp)
                    if (e.downscaled) Text(stringResource(R.string.video_export_downscaled), color = VyraColors.TextMuted, fontSize = 12.sp)
                    StatsBlock(e.stats, e.occlusionUsed)
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun SuitabilityPanel(s: VideoSuitability) {
    Panel(stringResource(R.string.video_suitability_title)) {
        Text(stringResource(when (s.verdict) {
            VideoSuitability.Verdict.GOOD -> R.string.video_suit_good
            VideoSuitability.Verdict.LIMITED -> R.string.video_suit_limited
            VideoSuitability.Verdict.UNSUITABLE -> R.string.video_suit_bad
        }), color = VyraColors.AccentText, fontSize = 14.sp)
        InfoRow(stringResource(R.string.video_suit_faces), "${s.framesWithFace} / ${s.sampledFrames}")
        InfoRow(stringResource(R.string.video_suit_eyes), "${s.framesEyesVisible} / ${s.sampledFrames}")
        InfoRow(stringResource(R.string.video_suit_multi), "${s.framesMultipleFaces}")
        InfoRow(stringResource(R.string.video_suit_hands), if (s.framesHandsNearEyes < 0) stringResource(R.string.video_not_checked) else "${s.framesHandsNearEyes}")
        InfoRow(stringResource(R.string.video_suit_yaw), Fmt.degPlain(s.maxAbsYawDeg))
        InfoRow(stringResource(R.string.video_suit_audio), stringResource(if (s.probe.audioMime == null) R.string.video_audio_none else if (s.audioSupported) R.string.video_yes else R.string.video_audio_unsupported))
        InfoRow(stringResource(R.string.video_suit_memory), stringResource(if (s.memoryOk) R.string.video_yes else R.string.video_suit_memory_low))
        Text(stringResource(R.string.video_suit_note), color = VyraColors.TextMuted, fontSize = 11.sp)
    }
}

@Composable
private fun StatsBlock(st: VideoRenderStats, occlusionUsed: Boolean) {
    Column(Modifier.fillMaxWidth().padding(top = 6.dp)) {
        Text(stringResource(R.string.video_stats_title), color = VyraColors.TextPrimary, fontSize = 13.sp)
        InfoRow(stringResource(R.string.video_stats_frames), "${st.framesProcessed}")
        InfoRow(stringResource(R.string.video_stats_tracked), "${st.framesTracked}")
        InfoRow(stringResource(R.string.video_stats_lost), "${st.framesLost + st.framesHeld}")
        InfoRow(stringResource(R.string.video_stats_transferred), "${st.framesTransferred}")
        InfoRow(stringResource(R.string.video_stats_blinks), "${st.blinks}")
        InfoRow(stringResource(R.string.video_stats_occluded), if (occlusionUsed) "${st.framesOccluded}" else stringResource(R.string.video_not_checked))
        InfoRow(stringResource(R.string.video_stats_redetect), "${st.reacquisitions}")
        InfoRow(stringResource(R.string.video_stats_ms), String.format(Locale.US, "%.0f ms", st.avgFrameMs))
        InfoRow(stringResource(R.string.video_stats_yaw), "${Fmt.degPlain(st.maxTransferredYawDeg)} / ${Fmt.degPlain(st.maxEstimatedYawDeg)}")
        Text(stringResource(R.string.video_stats_note), color = VyraColors.TextMuted, fontSize = 11.sp)
    }
}

private fun phaseText(p: VideoPhase) = when (p) {
    VideoPhase.READY -> R.string.video_phase_ready
    VideoPhase.ANALYZING -> R.string.video_phase_analyzing
    VideoPhase.TRACKING -> R.string.video_phase_tracking
    VideoPhase.PROCESSING -> R.string.video_phase_processing
    VideoPhase.RENDERING -> R.string.video_phase_rendering
    VideoPhase.COMPLETED -> R.string.video_phase_completed
    VideoPhase.FAILED -> R.string.video_phase_failed
    VideoPhase.CANCELLED -> R.string.video_phase_cancelled
}

@Composable
private fun errorText(code: String): String = when {
    code == "audio_unsupported" -> stringResource(R.string.video_err_audio)
    code == "out_of_memory" -> stringResource(R.string.video_err_memory)
    code == "models_download" -> stringResource(R.string.video_err_models)
    code == "gallery" -> stringResource(R.string.video_err_gallery)
    code == "unreadable" || code == "no_frames" -> stringResource(R.string.video_err_unreadable)
    else -> stringResource(R.string.video_err_generic, code)
}
