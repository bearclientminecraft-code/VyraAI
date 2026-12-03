package com.vyra.eyetransfer.ui.screens

import android.app.Application
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.vyra.eyetransfer.R
import com.vyra.eyetransfer.core.imageprocessing.ExifOrientation
import com.vyra.eyetransfer.core.utilities.Formatting
import com.vyra.eyetransfer.ui.asString
import com.vyra.eyetransfer.ui.components.AppHeader
import com.vyra.eyetransfer.core.geometry.OverlayRole
import com.vyra.eyetransfer.domain.analysis.EyeLandmarks
import com.vyra.eyetransfer.domain.analysis.FaceFeatures
import com.vyra.eyetransfer.ui.components.ErrorRow
import com.vyra.eyetransfer.ui.components.FaceOverlay
import com.vyra.eyetransfer.ui.components.legendColor
import com.vyra.eyetransfer.ui.components.InfoRow
import com.vyra.eyetransfer.ui.components.MediaActions
import com.vyra.eyetransfer.ui.components.MediaFrame
import com.vyra.eyetransfer.ui.components.Panel
import com.vyra.eyetransfer.ui.components.VyraButton
import com.vyra.eyetransfer.ui.components.ZoomableImage
import com.vyra.eyetransfer.ui.presets.ConfigurationsViewModel
import com.vyra.eyetransfer.ui.theme.VyraColors
import java.util.Locale

/**
 * Home: source material (Reference Photo) first, then target material (Target Photo, Target
 * Video). The two groups have their own headers and a divider so they cannot be confused.
 * View models are activity-scoped, so selections survive tab switches and language changes.
 */
@Composable
fun HomeScreen(
    scrollState: ScrollState,
    configurations: ConfigurationsViewModel,
    onOpenConfigurations: () -> Unit,
    onOpenMaskEditor: () -> Unit
) {
    val app = LocalContext.current.applicationContext as Application
    val reference: SourceViewModel = viewModel(
        key = "reference_photo",
        factory = remember { PhotoViewModelFactory(app, PhotoSlot.REFERENCE) }
    )
    val targetPhoto: SourceViewModel = viewModel(
        key = "target_photo",
        factory = remember { PhotoViewModelFactory(app, PhotoSlot.TARGET) }
    )
    val targetVideo: TargetVideoViewModel = viewModel(
        key = "target_video",
        factory = remember { TargetVideoViewModelFactory(app) }
    )

    Box(
        Modifier.fillMaxSize().background(VyraColors.Background).statusBarsPadding(),
        contentAlignment = Alignment.TopCenter
    ) {
        Column(
            Modifier
                .widthIn(max = 640.dp)
                .fillMaxWidth()
                .verticalScroll(scrollState)
                .padding(horizontal = 16.dp, vertical = 20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            AppHeader(R.string.app_tagline)

            ConfigurationCard(configurations, onOpenConfigurations)

            SectionHeader(R.string.section_source, R.string.section_source_hint)
            PhotoCard(PhotoSlot.REFERENCE, reference, onOpenMaskEditor)

            Box(Modifier.fillMaxWidth().padding(top = 8.dp).height(1.dp).background(VyraColors.Border))

            SectionHeader(R.string.section_target, R.string.section_target_hint)
            PhotoCard(PhotoSlot.TARGET, targetPhoto)
            VideoCard(targetVideo)
        }
    }
}

@Composable
private fun SectionHeader(@StringRes title: Int, @StringRes hint: Int) {
    Column(Modifier.fillMaxWidth()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.semantics(mergeDescendants = true) { heading() }
        ) {
            Box(Modifier.size(width = 3.dp, height = 14.dp).background(VyraColors.Accent))
            Text(
                stringResource(title), color = VyraColors.TextPrimary, fontSize = 13.sp,
                fontWeight = FontWeight.Bold, letterSpacing = 3.sp,
                modifier = Modifier.padding(start = 8.dp)
            )
        }
        Text(
            stringResource(hint), color = VyraColors.TextMuted, fontSize = 12.sp,
            modifier = Modifier.padding(top = 4.dp)
        )
    }
}

@Composable
private fun PhotoCard(slot: PhotoSlot, vm: SourceViewModel, onOpenMaskEditor: (() -> Unit)? = null) {
    val state by vm.state.collectAsStateWithLifecycle()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        vm.onImagePicked(uri) // null when the picker is cancelled: ignored by the view model
    }
    val launchPicker = {
        picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
    }
    val img = state.image
    val preview = state.preview
    val features = state.features
    val loading = state.loadingMessage?.asString()
    val locale = Locale.getDefault()
    val dash = "—"

    Panel(stringResource(slot.title)) {
        MediaFrame(loadingMessage = loading, dimWhenLoading = preview != null) {
            if (preview != null) {
                ZoomableImage(
                    bitmap = preview.bitmap,
                    contentDescription = if (img != null) {
                        stringResource(slot.previewDescription, img.width, img.height)
                    } else {
                        stringResource(slot.title)
                    },
                    modifier = Modifier.fillMaxSize(),
                    overlay = if (features != null && state.showOverlay) {
                        { zoom -> FaceOverlay(features, preview.width, preview.height, zoom) }
                    } else {
                        null
                    }
                )
            } else if (loading == null) {
                Text(
                    stringResource(slot.empty), color = VyraColors.TextMuted,
                    textAlign = TextAlign.Center, modifier = Modifier.padding(16.dp)
                )
            }
        }
        if (preview != null) {
            Text(
                stringResource(R.string.zoom_hint), color = VyraColors.TextMuted, fontSize = 11.sp,
                modifier = Modifier.padding(top = 6.dp)
            )
        }
        Spacer(Modifier.height(12.dp))
        MediaActions(
            hasMedia = img != null,
            enabled = !state.isLoading,
            selectLabel = stringResource(slot.select),
            replaceLabel = stringResource(slot.replace),
            removeLabel = stringResource(slot.remove),
            onSelect = { launchPicker() },
            onRemove = vm::removeImage
        )
        if (img != null) {
            Spacer(Modifier.height(8.dp))
            VyraButton(
                stringResource(R.string.btn_detect_eyes), vm::detectEyes,
                Modifier.fillMaxWidth(), enabled = !state.isLoading && preview != null, primary = true
            )
        }
        state.error?.let { ErrorRow(it.asString(), vm::dismissError) }
        if (features != null) {
            DetectionResults(features, state.showOverlay, vm::toggleOverlay, state.isLoading)
        }
        // Masks are prepared on the Reference Photo only, and only from a successful detection.
        if (slot == PhotoSlot.REFERENCE && features != null && onOpenMaskEditor != null) {
            Spacer(Modifier.height(8.dp))
            VyraButton(
                stringResource(R.string.btn_prepare_masks), onOpenMaskEditor,
                Modifier.fillMaxWidth(), enabled = !state.isLoading
            )
        }

        if (img != null) {
            Spacer(Modifier.height(8.dp))
            InfoRow(stringResource(R.string.info_file_name), img.displayName)
            InfoRow(stringResource(R.string.info_format), img.formatLabel)
            InfoRow(
                stringResource(R.string.info_dimensions),
                stringResource(
                    R.string.info_dimensions_value, img.width, img.height,
                    Formatting.megapixels(img.width, img.height, locale, stringResource(R.string.unit_megapixel))
                )
            )
            if (img.exifOrientation != ExifOrientation.NORMAL) {
                InfoRow(
                    stringResource(R.string.info_orientation),
                    stringResource(R.string.info_orientation_value, img.exifOrientation, img.storedWidth, img.storedHeight)
                )
            }
            InfoRow(
                stringResource(R.string.info_file_size),
                Formatting.fileSize(
                    img.sizeBytes, locale,
                    stringResource(R.string.unit_byte), stringResource(R.string.unit_kilobyte), stringResource(R.string.unit_megabyte)
                )
            )
            InfoRow(
                stringResource(R.string.info_preview),
                when {
                    preview == null -> dash
                    preview.downscaled -> stringResource(R.string.info_preview_downscaled, preview.width, preview.height)
                    else -> stringResource(R.string.info_preview_full)
                }
            )
            if (minOf(img.width, img.height) < 512) {
                Text(
                    stringResource(R.string.low_resolution_note),
                    color = VyraColors.TextMuted, fontSize = 12.sp,
                    modifier = Modifier.padding(top = 6.dp)
                )
            }
        }
    }
}

@Composable
private fun VideoCard(vm: TargetVideoViewModel) {
    val state by vm.state.collectAsStateWithLifecycle()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        vm.onVideoPicked(uri)
    }
    val launchPicker = {
        picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly))
    }
    val video = state.video
    val thumbnail = state.thumbnail
    val loading = state.loadingMessage?.asString()
    val locale = Locale.getDefault()

    Panel(stringResource(R.string.card_target_video)) {
        MediaFrame(loadingMessage = loading, dimWhenLoading = thumbnail != null) {
            if (thumbnail != null && video != null) {
                Image(
                    bitmap = thumbnail,
                    contentDescription = stringResource(R.string.desc_video_preview, video.width, video.height),
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize()
                )
            } else if (loading == null) {
                Text(
                    stringResource(if (video != null) R.string.video_no_thumbnail else R.string.empty_target_video),
                    color = VyraColors.TextMuted, textAlign = TextAlign.Center,
                    modifier = Modifier.padding(16.dp)
                )
            }
        }
        Spacer(Modifier.height(12.dp))
        MediaActions(
            hasMedia = video != null,
            enabled = !state.isLoading,
            selectLabel = stringResource(R.string.btn_select_target_video),
            replaceLabel = stringResource(R.string.btn_replace_target_video),
            removeLabel = stringResource(R.string.btn_remove_target_video),
            onSelect = { launchPicker() },
            onRemove = vm::removeVideo
        )
        state.error?.let { ErrorRow(it.asString(), vm::dismissError) }

        if (video != null) {
            Spacer(Modifier.height(8.dp))
            InfoRow(stringResource(R.string.info_file_name), video.displayName)
            InfoRow(stringResource(R.string.info_format), video.formatLabel)
            InfoRow(
                stringResource(R.string.info_dimensions),
                stringResource(R.string.info_dimensions_video_value, video.width, video.height)
            )
            InfoRow(stringResource(R.string.info_duration), Formatting.duration(video.durationMs))
            InfoRow(
                stringResource(R.string.info_file_size),
                Formatting.fileSize(
                    video.sizeBytes, locale,
                    stringResource(R.string.unit_byte), stringResource(R.string.unit_kilobyte), stringResource(R.string.unit_megabyte)
                )
            )
        }
    }
}

@Composable
private fun ConfigurationCard(vm: ConfigurationsViewModel, onOpen: () -> Unit) {
    val state by vm.state.collectAsStateWithLifecycle()
    val active = state.active
    Panel(stringResource(R.string.card_configuration)) {
        Text(
            active?.name ?: stringResource(R.string.config_none),
            color = if (active != null) VyraColors.TextPrimary else VyraColors.TextMuted,
            fontSize = 16.sp
        )
        if (active != null && state.hasUnsavedChanges) {
            Text(
                stringResource(R.string.config_state_modified),
                color = VyraColors.AccentText, fontSize = 12.sp, modifier = Modifier.padding(top = 2.dp)
            )
        }
        Spacer(Modifier.height(12.dp))
        VyraButton(stringResource(R.string.btn_manage_configs), onOpen, Modifier.fillMaxWidth())
    }
}

@Composable
private fun DetectionResults(features: FaceFeatures, showOverlay: Boolean, onToggle: () -> Unit, busy: Boolean) {
    Spacer(Modifier.height(12.dp))
    InfoRow(stringResource(R.string.info_faces), features.faceCount.toString())
    EyeRow(R.string.info_left_eye, features.leftEye, features)
    EyeRow(R.string.info_right_eye, features.rightEye, features)
    InfoRow(stringResource(R.string.info_eyebrows), stringResource(R.string.info_found))
    for (w in features.warnings) {
        Text(
            AnalysisMessages.forWarning(w, features.faceCount).asString(),
            color = VyraColors.AccentText, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp)
        )
    }
    Text(
        stringResource(R.string.analysis_pupil_note),
        color = VyraColors.TextMuted, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp)
    )
    Spacer(Modifier.height(8.dp))
    VyraButton(
        stringResource(if (showOverlay) R.string.btn_hide_overlay else R.string.btn_show_overlay),
        onToggle, Modifier.fillMaxWidth(), enabled = !busy
    )
    if (showOverlay) {
        Column(Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            LegendRow(OverlayRole.EYE_OUTLINE, R.string.legend_eyelids)
            LegendRow(OverlayRole.EYE_CORNER, R.string.legend_corners)
            LegendRow(OverlayRole.IRIS, R.string.legend_iris)
            LegendRow(OverlayRole.EYEBROW, R.string.legend_brows)
        }
    }
}

@Composable
private fun EyeRow(@StringRes label: Int, eye: EyeLandmarks, f: FaceFeatures) {
    val diameter = (eye.irisRadiusPx(f.imageWidth, f.imageHeight) * 2f).toInt()
    val opening = (eye.openness(f.imageWidth, f.imageHeight) * 100f).toInt()
    InfoRow(stringResource(label), stringResource(R.string.info_eye_value, diameter, opening))
}

@Composable
private fun LegendRow(role: OverlayRole, @StringRes label: Int) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(10.dp).background(legendColor(role)))
        Text(stringResource(label), color = VyraColors.TextMuted, fontSize = 12.sp, modifier = Modifier.padding(start = 8.dp))
    }
}
