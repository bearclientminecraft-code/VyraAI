package com.vyra.eyetransfer.ui.screens

import android.app.Application
import android.net.Uri
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.vyra.eyetransfer.R
import com.vyra.eyetransfer.core.videoprocessing.VideoThumbnail
import com.vyra.eyetransfer.data.video.LocalTargetVideoRepository
import com.vyra.eyetransfer.domain.models.TargetVideo
import com.vyra.eyetransfer.domain.repositories.TargetVideoRepository
import com.vyra.eyetransfer.ui.UiText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class VideoUiState(
    val isLoading: Boolean = false,
    val loadingMessage: UiText? = null,
    val video: TargetVideo? = null,
    /** Display only; never an input for processing. Null when no frame could be read. */
    val thumbnail: ImageBitmap? = null,
    val error: UiText? = null
)

class TargetVideoViewModel(
    app: Application,
    private val repository: TargetVideoRepository = LocalTargetVideoRepository(app)
) : AndroidViewModel(app) {

    private val _state = MutableStateFlow(VideoUiState(isLoading = true, loadingMessage = UiText(R.string.status_loading)))
    val state: StateFlow<VideoUiState> = _state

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
    fun onVideoPicked(uri: Uri?) {
        if (uri == null) return
        if (!beginOperation(UiText(R.string.status_importing_video))) {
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

    fun removeVideo() {
        if (!beginOperation(UiText(R.string.status_removing_video))) return
        viewModelScope.launch {
            try {
                repository.remove()
                _state.value = VideoUiState()
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                fail(t)
            }
        }
    }

    fun dismissError() = _state.update { it.copy(error = null) }

    private fun fail(t: Throwable) =
        _state.update { it.copy(isLoading = false, loadingMessage = null, error = ImportMessages.forThrowable(t)) }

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

    private suspend fun show(video: TargetVideo) {
        _state.update {
            it.copy(
                video = video, thumbnail = null, isLoading = true,
                loadingMessage = UiText(R.string.status_reading_frame), error = null
            )
        }
        val frame = withContext(Dispatchers.Default) {
            VideoThumbnail.extract(video.filePath, video.width, video.height, video.durationMs)
        }
        _state.update {
            it.copy(isLoading = false, loadingMessage = null, thumbnail = frame?.asImageBitmap())
        }
    }
}
