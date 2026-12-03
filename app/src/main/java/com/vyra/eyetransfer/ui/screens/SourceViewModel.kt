package com.vyra.eyetransfer.ui.screens

import android.app.ActivityManager
import android.app.Application
import android.net.Uri
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.vyra.eyetransfer.R
import com.vyra.eyetransfer.core.imageprocessing.PreviewDecoder
import com.vyra.eyetransfer.data.analysis.MediaPipeFaceAnalyzer
import com.vyra.eyetransfer.data.image.LocalSourceImageRepository
import com.vyra.eyetransfer.domain.analysis.AnalysisResult
import com.vyra.eyetransfer.domain.analysis.FaceFeatures
import com.vyra.eyetransfer.domain.analysis.SourceImageAnalyzer
import com.vyra.eyetransfer.domain.models.SourceImage
import com.vyra.eyetransfer.domain.repositories.SourceImageRepository
import com.vyra.eyetransfer.ui.UiText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** UI-side preview. Display only: it is down-scaled and must never feed image analysis. */
data class PreviewState(
    val bitmap: ImageBitmap,
    val width: Int,
    val height: Int,
    val downscaled: Boolean
)

data class SourceUiState(
    val isLoading: Boolean = false,
    val loadingMessage: UiText? = null,
    val image: SourceImage? = null,
    val preview: PreviewState? = null,
    /** Result of the last successful eye detection for the current image; null before / after a failure. */
    val features: FaceFeatures? = null,
    val showOverlay: Boolean = true,
    val error: UiText? = null
)

/**
 * Holds one photo slot (Reference Photo or Target Photo). Each slot gets its own instance with
 * its own repository / storage directory, see [PhotoSlot].
 */
class SourceViewModel(
    app: Application,
    private val repository: SourceImageRepository = LocalSourceImageRepository(app),
    private val analyzer: SourceImageAnalyzer = MediaPipeFaceAnalyzer(app)
) : AndroidViewModel(app) {

    private val previewMaxLongSide: Int =
        if (app.getSystemService(ActivityManager::class.java)?.isLowRamDevice == true) 1536
        else PreviewDecoder.DEFAULT_MAX_LONG_SIDE

    private val _state = MutableStateFlow(SourceUiState(isLoading = true, loadingMessage = UiText(R.string.status_loading)))
    val state: StateFlow<SourceUiState> = _state

    init {
        viewModelScope.launch {
            try {
                val existing = repository.load()
                if (existing != null) show(existing) else idle()
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                fail(t)
            }
        }
    }

    /** Photo Picker result. A null Uri (picker cancelled / nothing selected) is ignored. */
    fun onImagePicked(uri: Uri?) {
        if (uri == null) return
        if (!beginOperation(UiText(R.string.status_importing_photo))) {
            _state.update { it.copy(error = ImportMessages.BUSY) }
            return
        }
        viewModelScope.launch {
            try {
                repository.import(uri).fold(
                    onSuccess = { show(it) },
                    onFailure = { e -> fail(e) }
                )
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                fail(t)
            }
        }
    }

    fun removeImage() {
        if (!beginOperation(UiText(R.string.status_removing_photo))) return
        viewModelScope.launch {
            try {
                repository.remove()
                _state.value = SourceUiState()
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                fail(t)
            }
        }
    }

    /** Runs real face / eye landmark detection on the stored photo. Detection only; nothing is changed. */
    fun detectEyes() {
        val image = _state.value.image ?: return
        if (!beginOperation(UiText(R.string.status_detecting))) return
        viewModelScope.launch {
            try {
                when (val result = analyzer.analyze(image)) {
                    is AnalysisResult.Success -> _state.update {
                        it.copy(isLoading = false, loadingMessage = null, features = result.features, showOverlay = true)
                    }
                    is AnalysisResult.Failure -> _state.update {
                        it.copy(
                            isLoading = false, loadingMessage = null, features = null,
                            error = AnalysisMessages.forFailure(result.reason)
                        )
                    }
                }
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                fail(t)
            }
        }
    }

    fun toggleOverlay() = _state.update { it.copy(showOverlay = !it.showOverlay) }

    fun dismissError() = _state.update { it.copy(error = null) }

    private fun fail(t: Throwable) =
        _state.update { it.copy(isLoading = false, loadingMessage = null, error = ImportMessages.forThrowable(t)) }

    /** Marks the state busy synchronously (main thread), so two taps cannot start two operations. */
    private fun beginOperation(message: UiText): Boolean {
        var started = false
        _state.update { s ->
            if (s.isLoading) {
                started = false
                s
            } else {
                started = true
                s.copy(isLoading = true, loadingMessage = message, error = null)
            }
        }
        return started
    }

    private fun idle() = _state.update { it.copy(isLoading = false, loadingMessage = null) }

    private suspend fun show(image: SourceImage) {
        // Drop the previous preview first so old and new bitmaps never coexist in memory.
        _state.update {
            it.copy(
                image = image, preview = null, features = null, isLoading = true,
                loadingMessage = UiText(R.string.status_rendering_preview), error = null
            )
        }
        val result = withContext(Dispatchers.Default) {
            runCatching { PreviewDecoder.decode(image.filePath, image.exifOrientation, previewMaxLongSide) }
        }
        result.fold(
            onSuccess = { p ->
                _state.update {
                    it.copy(
                        isLoading = false,
                        loadingMessage = null,
                        preview = PreviewState(p.bitmap.asImageBitmap(), p.bitmap.width, p.bitmap.height, p.isDownscaled)
                    )
                }
            },
            onFailure = { e ->
                if (e is CancellationException) throw e
                _state.update {
                    it.copy(isLoading = false, loadingMessage = null, error = UiText(R.string.err_preview_failed))
                }
            }
        )
    }
}
