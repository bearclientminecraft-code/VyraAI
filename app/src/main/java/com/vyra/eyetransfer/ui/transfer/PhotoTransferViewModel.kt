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
import com.vyra.eyetransfer.data.transfer.TransferOutcome
import com.vyra.eyetransfer.data.transfer.TransferStage
import com.vyra.eyetransfer.domain.models.SourceImage
import com.vyra.eyetransfer.domain.transfer.EyeRenderReport
import com.vyra.eyetransfer.domain.transfer.TransferParams
import com.vyra.eyetransfer.ui.UiText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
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

data class TransferResultUi(
    val inputs: TransferInputs,
    val params: TransferParams,
    val file: File,
    val width: Int,
    val height: Int,
    val before: ImageBitmap,
    val after: ImageBitmap,
    val eyes: List<EyeRenderReport>,
    val faceRotationDegrees: Double,
    val faceScale: Double,
    val referenceSampleSize: Int
)

data class TransferUiState(
    val params: TransferParams = TransferParams(),
    val isProcessing: Boolean = false,
    val stage: UiText? = null,
    val result: TransferResultUi? = null,
    val error: UiText? = null,
    val isSaving: Boolean = false,
    val savedMessage: UiText? = null
) {
    /** Result exists but was made with other settings than the current ones. */
    val resultIsOutdated: Boolean get() = result != null && result.params != params
}

/**
 * Photo Eye Transfer screen state. The two input photos live in the existing Reference / Target
 * [com.vyra.eyetransfer.ui.screens.SourceViewModel] slots; this view model only runs the transfer
 * and owns the result.
 */
class PhotoTransferViewModel(
    app: Application,
    private val processor: PhotoEyeTransferProcessor = PhotoEyeTransferProcessor(app),
    private val exporter: GalleryExporter = GalleryExporter(app)
) : AndroidViewModel(app) {

    private val _state = MutableStateFlow(TransferUiState())
    val state: StateFlow<TransferUiState> = _state
    private var job: Job? = null

    fun setStrength(value: Float) = _state.update {
        it.copy(params = it.params.copy(strength = value.coerceIn(TransferParams.MIN_STRENGTH, 1f)))
    }

    fun setMatchColor(value: Boolean) = _state.update { it.copy(params = it.params.copy(matchColor = value)) }

    fun setMatchTexture(value: Boolean) = _state.update { it.copy(params = it.params.copy(matchTexture = value)) }

    /** Called whenever the selected photos change; a result made from other photos is discarded. */
    fun onInputsChanged(reference: SourceImage?, target: SourceImage?) {
        val current = if (reference != null && target != null) TransferInputs.of(reference, target) else null
        val result = _state.value.result ?: return
        if (result.inputs != current) _state.update { it.copy(result = null, savedMessage = null) }
    }

    /** Runs (or re-runs) the transfer. Both photos are required; the button is disabled otherwise. */
    fun process(reference: SourceImage?, target: SourceImage?) {
        if (reference == null || target == null) {
            _state.update { it.copy(error = UiText(R.string.transfer_err_need_both)) }
            return
        }
        if (_state.value.isProcessing) return
        val params = _state.value.params
        _state.update {
            it.copy(isProcessing = true, stage = stageText(TransferStage.CHECKING), error = null, savedMessage = null)
        }
        job = viewModelScope.launch {
            try {
                val outcome = processor.process(reference, target, params) { stage ->
                    _state.update { s -> s.copy(stage = stageText(stage)) }
                }
                when (outcome) {
                    is TransferOutcome.Success -> {
                        val o = outcome.output
                        _state.update {
                            it.copy(
                                isProcessing = false, stage = null,
                                result = TransferResultUi(
                                    inputs = TransferInputs.of(reference, target), params = params, file = o.file,
                                    width = o.width, height = o.height,
                                    before = o.before.asImageBitmap(), after = o.after.asImageBitmap(),
                                    eyes = o.eyes, faceRotationDegrees = o.faceRotationDegrees,
                                    faceScale = o.faceScale, referenceSampleSize = o.referenceSampleSize
                                )
                            )
                        }
                    }
                    is TransferOutcome.Failure -> _state.update {
                        it.copy(isProcessing = false, stage = null, error = TransferMessages.forError(outcome.error))
                    }
                }
            } catch (c: CancellationException) {
                _state.update { it.copy(isProcessing = false, stage = null) }
                throw c
            } catch (t: Throwable) {
                _state.update { it.copy(isProcessing = false, stage = null, error = UiText(R.string.transfer_err_unexpected)) }
            }
        }
    }

    fun cancel() {
        job?.cancel()
    }

    fun saveToGallery() {
        val result = _state.value.result ?: return
        if (_state.value.isSaving) return
        _state.update { it.copy(isSaving = true, savedMessage = null, error = null) }
        viewModelScope.launch {
            try {
                exporter.export(result.file)
                _state.update { it.copy(isSaving = false, savedMessage = UiText(R.string.transfer_saved, listOf(GalleryExporter.ALBUM))) }
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                _state.update { it.copy(isSaving = false, error = UiText(R.string.transfer_err_gallery)) }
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
        }
    )
}

class PhotoTransferViewModelFactory(private val app: Application) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T = PhotoTransferViewModel(app) as T
}
