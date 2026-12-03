package com.vyra.eyetransfer.ui.transfer

import android.app.Application
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.vyra.eyetransfer.R
import com.vyra.eyetransfer.data.transfer.GalleryExporter
import com.vyra.eyetransfer.data.transfer.PhotoEyeTransferProcessor
import com.vyra.eyetransfer.data.transfer.RenderQuality
import com.vyra.eyetransfer.data.transfer.ReshapeSettings
import com.vyra.eyetransfer.data.transfer.TransferOutcome
import com.vyra.eyetransfer.data.transfer.TransferStage
import com.vyra.eyetransfer.domain.analysis.AnalysisResult
import com.vyra.eyetransfer.domain.analysis.FaceFeatures
import com.vyra.eyetransfer.domain.eyeanalysis.EyeAnalyzer
import com.vyra.eyetransfer.domain.eyeanalysis.FaceEyeAnalysis
import com.vyra.eyetransfer.domain.eyeshape.ComposedFace
import com.vyra.eyetransfer.domain.eyeshape.EyeAdjustments
import com.vyra.eyetransfer.domain.eyeshape.GazeMode
import com.vyra.eyetransfer.domain.eyeshape.TransferMode
import com.vyra.eyetransfer.domain.models.SourceImage
import com.vyra.eyetransfer.domain.transfer.EyeRenderReport
import com.vyra.eyetransfer.domain.transfer.FaceGeometryPx
import com.vyra.eyetransfer.domain.transfer.TransferParams
import com.vyra.eyetransfer.ui.UiText
import com.vyra.eyetransfer.ui.screens.AnalysisMessages
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File

/** Identity of the two inputs a result was made from (stored file + size). */
data class TransferInputs(val referencePath: String, val referenceSize: Long, val targetPath: String, val targetSize: Long) {
    companion object {
        fun of(reference: SourceImage, target: SourceImage) =
            TransferInputs(reference.filePath, reference.sizeBytes, target.filePath, target.sizeBytes)
    }
}

/** Automatic analysis of one imported photo. */
data class PhotoAnalysisUi(
    val imagePath: String,
    val isLoading: Boolean = true,
    val features: FaceFeatures? = null,
    val analysis: FaceEyeAnalysis? = null,
    val error: UiText? = null
)

class TransferResultUi(
    val inputs: TransferInputs,
    val settings: ReshapeSettings,
    val file: File,
    val width: Int,
    val height: Int,
    val before: ImageBitmap,
    val after: ImageBitmap,
    val eyes: List<EyeRenderReport>,
    val composed: ComposedFace,
    val finalGeometry: FaceGeometryPx,
    val plannedAnalysis: FaceEyeAnalysis?,
    val measuredFeatures: FaceFeatures?,
    val measuredAnalysis: FaceEyeAnalysis?
)

data class TransferUiState(
    val settings: ReshapeSettings = ReshapeSettings(),
    val reference: PhotoAnalysisUi? = null,
    val target: PhotoAnalysisUi? = null,
    val isProcessing: Boolean = false,
    val stage: UiText? = null,
    val result: TransferResultUi? = null,
    val error: UiText? = null,
    val isSaving: Boolean = false,
    val savedMessage: UiText? = null
) {
    val resultIsOutdated: Boolean get() = result != null && result.settings != settings
}

/**
 * Shared by the Transfer and Eye Analysis tabs (same activity-scoped key). Photos are analysed
 * automatically as soon as they are imported; once a result exists, every manual change re-renders
 * it (debounced, preview resolution) without re-importing or re-detecting.
 */
class PhotoTransferViewModel(
    app: Application,
    private val processor: PhotoEyeTransferProcessor = PhotoEyeTransferProcessor(app),
    private val exporter: GalleryExporter = GalleryExporter(app)
) : AndroidViewModel(app) {

    private val _state = MutableStateFlow(TransferUiState())
    val state: StateFlow<TransferUiState> = _state
    private var job: Job? = null
    private var refJob: Job? = null
    private var tgtJob: Job? = null
    private var reference: SourceImage? = null
    private var target: SourceImage? = null

    // ---- automatic analysis -------------------------------------------------------------------

    fun onInputsChanged(reference: SourceImage?, target: SourceImage?) {
        if (reference?.filePath != this.reference?.filePath || reference?.sizeBytes != this.reference?.sizeBytes) {
            this.reference = reference
            refJob?.cancel()
            _state.update { it.copy(reference = reference?.let { r -> PhotoAnalysisUi(r.filePath) }) }
            if (reference != null) refJob = viewModelScope.launch { analyze(reference, isReference = true) }
        }
        if (target?.filePath != this.target?.filePath || target?.sizeBytes != this.target?.sizeBytes) {
            this.target = target
            tgtJob?.cancel()
            _state.update { it.copy(target = target?.let { t -> PhotoAnalysisUi(t.filePath) }) }
            if (target != null) tgtJob = viewModelScope.launch { analyze(target, isReference = false) }
        }
        val current = if (reference != null && target != null) TransferInputs.of(reference, target) else null
        val result = _state.value.result
        if (result != null && result.inputs != current) _state.update { it.copy(result = null, savedMessage = null) }
    }

    private suspend fun analyze(image: SourceImage, isReference: Boolean) {
        val ui = try {
            when (val r = processor.analyze(image)) {
                is AnalysisResult.Success -> {
                    val a = EyeAnalyzer.analyze(r.features)
                    PhotoAnalysisUi(image.filePath, false, r.features, a, if (a == null) UiText(R.string.transfer_err_inconsistent) else null)
                }
                is AnalysisResult.Failure -> PhotoAnalysisUi(image.filePath, false, error = AnalysisMessages.forFailure(r.reason))
            }
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            PhotoAnalysisUi(image.filePath, false, error = UiText(R.string.transfer_err_unexpected))
        }
        _state.update { if (isReference) it.copy(reference = ui) else it.copy(target = ui) }
    }

    // ---- settings --------------------------------------------------------------------------------

    fun setMode(mode: TransferMode) = changeSettings { it.copy(mode = mode) }
    fun setGaze(gaze: GazeMode) = changeSettings { it.copy(gaze = gaze) }
    fun setAdjustments(transform: (EyeAdjustments) -> EyeAdjustments) = changeSettings { it.copy(adjustments = transform(it.adjustments)) }
    fun setAppearance(transform: (TransferParams) -> TransferParams) = changeSettings { it.copy(appearance = transform(it.appearance)) }
    fun resetAdjustments() = changeSettings { it.copy(adjustments = EyeAdjustments()) }

    private fun changeSettings(transform: (ReshapeSettings) -> ReshapeSettings) {
        _state.update { it.copy(settings = transform(it.settings), savedMessage = null) }
        // Manual changes update an existing result automatically.
        if (_state.value.result != null) scheduleRerender()
    }

    private fun scheduleRerender() {
        job?.cancel()
        job = viewModelScope.launch {
            delay(RERENDER_DEBOUNCE_MS)
            runPreview()
        }
    }

    // ---- processing ----------------------------------------------------------------------------

    fun process() {
        job?.cancel()
        job = viewModelScope.launch { runPreview() }
    }

    fun cancel() {
        job?.cancel()
        _state.update { it.copy(isProcessing = false, stage = null) }
    }

    private suspend fun runPreview() {
        val ref = reference; val tgt = target
        if (ref == null || tgt == null) {
            _state.update { it.copy(error = UiText(R.string.transfer_err_need_both)) }
            return
        }
        val settings = _state.value.settings
        _state.update { it.copy(isProcessing = true, stage = stageText(TransferStage.CHECKING), error = null) }
        try {
            when (val outcome = processor.process(ref, tgt, settings, RenderQuality.PREVIEW) { s -> _state.update { st -> st.copy(stage = stageText(s)) } }) {
                is TransferOutcome.Success -> {
                    val o = outcome.output
                    val ui = TransferResultUi(
                        TransferInputs.of(ref, tgt), settings, o.file, o.width, o.height,
                        o.before.asImageBitmap(), o.after.asImageBitmap(), o.eyes, o.composed, o.finalGeometry,
                        o.plannedAnalysis, o.measuredFeatures, o.measuredAnalysis
                    )
                    _state.update { it.copy(isProcessing = false, stage = null, result = ui) }
                }
                is TransferOutcome.Failure -> _state.update {
                    it.copy(isProcessing = false, stage = null, error = TransferMessages.forError(outcome.error))
                }
            }
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            _state.update { it.copy(isProcessing = false, stage = null, error = UiText(R.string.transfer_err_unexpected)) }
        }
    }

    /** Renders the current settings at full resolution and copies that file into the gallery. */
    fun saveToGallery() {
        val ref = reference ?: return
        val tgt = target ?: return
        if (_state.value.isSaving || _state.value.result == null) return
        job?.cancel()
        val settings = _state.value.settings
        _state.update { it.copy(isSaving = true, savedMessage = null, error = null, stage = UiText(R.string.transfer_stage_full_res)) }
        viewModelScope.launch {
            try {
                when (val outcome = processor.process(ref, tgt, settings, RenderQuality.FULL) { }) {
                    is TransferOutcome.Success -> {
                        outcome.output.before.recycle(); outcome.output.after.recycle()
                        exporter.export(outcome.output.file)
                        _state.update {
                            it.copy(
                                isSaving = false, stage = null,
                                savedMessage = UiText(R.string.transfer_saved_full, listOf(GalleryExporter.ALBUM, outcome.output.width, outcome.output.height))
                            )
                        }
                    }
                    is TransferOutcome.Failure -> _state.update {
                        it.copy(isSaving = false, stage = null, error = TransferMessages.forError(outcome.error))
                    }
                }
            } catch (c: CancellationException) {
                _state.update { it.copy(isSaving = false, stage = null) }
                throw c
            } catch (t: Throwable) {
                _state.update { it.copy(isSaving = false, stage = null, error = UiText(R.string.transfer_err_gallery)) }
            }
        }
    }

    fun onGalleryPermissionDenied() = _state.update { it.copy(error = UiText(R.string.transfer_err_gallery_permission)) }
    fun dismissError() = _state.update { it.copy(error = null) }
    fun dismissSaved() = _state.update { it.copy(savedMessage = null) }

    private fun stageText(stage: TransferStage) = UiText(
        when (stage) {
            TransferStage.CHECKING -> R.string.transfer_stage_checking
            TransferStage.DETECTING_REFERENCE -> R.string.transfer_stage_detect_reference
            TransferStage.DETECTING_TARGET -> R.string.transfer_stage_detect_target
            TransferStage.ALIGNING -> R.string.transfer_stage_aligning
            TransferStage.RENDERING -> R.string.transfer_stage_rendering
            TransferStage.SAVING -> R.string.transfer_stage_saving
            TransferStage.MEASURING -> R.string.transfer_stage_measuring
        }
    )

    companion object {
        const val RERENDER_DEBOUNCE_MS = 700L
    }
}

class PhotoTransferViewModelFactory(private val app: Application) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T = PhotoTransferViewModel(app) as T
}
