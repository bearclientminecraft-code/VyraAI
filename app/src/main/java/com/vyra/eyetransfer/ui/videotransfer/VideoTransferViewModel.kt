package com.vyra.eyetransfer.ui.videotransfer

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.vyra.eyetransfer.core.imageprocessing.ProcessingImageLoader
import com.vyra.eyetransfer.data.analysis.MediaPipeFaceAnalyzer
import com.vyra.eyetransfer.data.transfer.BitmapSurface
import com.vyra.eyetransfer.domain.appearance.AppearanceSettings
import com.vyra.eyetransfer.domain.appearance.ReferenceAppearance
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.vyra.eyetransfer.data.video.ProcessingQuality
import com.vyra.eyetransfer.data.video.TrackingQuality
import com.vyra.eyetransfer.data.video.VideoRenderConfig
import com.vyra.eyetransfer.data.video.VideoRenderResult
import com.vyra.eyetransfer.data.video.VideoSuitability
import com.vyra.eyetransfer.data.video.VideoTransferEngine
import com.vyra.eyetransfer.domain.analysis.AnalysisResult
import com.vyra.eyetransfer.domain.analysis.FaceFeatures
import com.vyra.eyetransfer.domain.eyeanalysis.EyeAnalyzer
import com.vyra.eyetransfer.domain.eyeanalysis.FaceEyeAnalysis
import com.vyra.eyetransfer.domain.models.SourceImage
import com.vyra.eyetransfer.domain.models.TargetVideo
import com.vyra.eyetransfer.domain.transfer.FaceGeometryPx
import com.vyra.eyetransfer.domain.videorender.VideoRenderStats
import com.vyra.eyetransfer.domain.videotransfer.ReferenceEyeProfile
import com.vyra.eyetransfer.domain.videotransfer.VideoShapeSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File

/** Long side of the Reference photo used to build its eye + eyebrow appearance for video. */
private const val REFERENCE_MAX_SIDE = 2048

enum class VideoPhase { READY, ANALYZING, TRACKING, PROCESSING, RENDERING, COMPLETED, FAILED, CANCELLED }

/** Video-only settings; the shape settings come from Photo Eye Transfer (shared view model). */
data class VideoOptions(
    val exportQuality: ProcessingQuality = ProcessingQuality.HIGH,
    val tracking: TrackingQuality = TrackingQuality.BALANCED,
    val occlusion: Boolean = true,
    val smoothing: Float = 0.6f,
    /** Full eye + eyebrow appearance of the Reference (false = only the eye shape, as before). */
    val appearance: Boolean = true
)

data class RenderedVideo(val file: File, val width: Int, val height: Int, val stats: VideoRenderStats, val shape: VideoShapeSettings, val options: VideoOptions, val occlusionUsed: Boolean, val downscaled: Boolean)

data class VideoTransferUiState(
    val phase: VideoPhase = VideoPhase.READY,
    val task: Task? = null,
    /** Real progress 0..1 of the current task (timeline position or sampled frames). */
    val progress: Float = 0f,
    val progressText: String? = null,
    val reference: FaceEyeAnalysis? = null,
    val referenceFailed: Boolean = false,
    val suitability: VideoSuitability? = null,
    val options: VideoOptions = VideoOptions(),
    val preview: RenderedVideo? = null,
    val export: RenderedVideo? = null,
    val savedToGallery: Boolean = false,
    val liveStats: VideoRenderStats? = null,
    val modelsAvailable: Boolean = false,
    val error: String? = null
) {
    enum class Task { ANALYZE, MODELS, PREVIEW, EXPORT }
    val busy: Boolean get() = task != null
}

/**
 * Video Eye Transfer screen logic. Long work runs in viewModelScope: it survives screen rotation and
 * is cancelled (resources released, temporary files deleted) when the screen is closed for good.
 */
class VideoTransferViewModel(app: Application) : AndroidViewModel(app) {
    private val engine = VideoTransferEngine(app)
    private val analyzer = MediaPipeFaceAnalyzer(app)
    private val _state = MutableStateFlow(VideoTransferUiState(modelsAvailable = engine.models.allAvailable))
    val state: StateFlow<VideoTransferUiState> = _state
    private var job: Job? = null
    @Volatile private var cancelRequested = false
    private var profile: ReferenceEyeProfile? = null
    private var appearance: ReferenceAppearance? = null
    /** Element toggles and per-eye / brow adjustments for the appearance transfer. */
    var appearanceSettings: AppearanceSettings = AppearanceSettings()

    private suspend fun buildAppearance(reference: SourceImage, features: FaceFeatures): ReferenceAppearance? = runCatching {
        val bm = ProcessingImageLoader.load(reference, REFERENCE_MAX_SIDE).bitmap
        try {
            ReferenceAppearance.build(BitmapSurface(bm), FaceGeometryPx.from(features, bm.width, bm.height), features.headPose)
        } finally {
            bm.recycle()
        }
    }.getOrNull()
    private var referenceKey: String? = null
    private var videoKey: String? = null

    /** Called whenever the selected Reference photo / Target video changes. */
    fun onInputs(reference: SourceImage?, referenceFeatures: FaceFeatures?, video: TargetVideo?) {
        val rKey = reference?.let { "${it.filePath}|${it.sizeBytes}" }
        val vKey = video?.let { "${it.filePath}|${it.sizeBytes}" }
        if (rKey == referenceKey && vKey == videoKey) return
        val refChanged = rKey != referenceKey
        referenceKey = rKey; videoKey = vKey
        cancel()
        if (refChanged) { profile = null; _state.update { it.copy(reference = null, referenceFailed = false) } }
        _state.update { it.copy(phase = VideoPhase.READY, preview = null, export = null, suitability = if (vKey == null) null else it.suitability, savedToGallery = false, error = null) }
        if (reference == null || video == null) return
        job = viewModelScope.launch {
            try {
                _state.update { it.copy(phase = VideoPhase.ANALYZING, task = VideoTransferUiState.Task.ANALYZE, progress = 0f) }
                if (profile == null) {
                    val features = referenceFeatures ?: when (val r = analyzer.analyze(reference)) {
                        is AnalysisResult.Success -> r.features
                        is AnalysisResult.Failure -> null
                    }
                    if (features == null) {
                        _state.update { it.copy(phase = VideoPhase.FAILED, task = null, referenceFailed = true) }
                        return@launch
                    }
                    profile = ReferenceEyeProfile(FaceGeometryPx.from(features, reference.width, reference.height), features.headPose)
                    // Reference eye + eyebrow appearance, prepared once for every video frame.
                    appearance = withContext(Dispatchers.Default) { buildAppearance(reference, features) }
                    _state.update { it.copy(reference = EyeAnalyzer.analyze(features)) }
                }
                val s = engine.checkSuitability(video.filePath) { k, n -> _state.update { it.copy(progress = k.toFloat() / n) } }
                _state.update { it.copy(suitability = s, phase = VideoPhase.READY, task = null, progress = 1f) }
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                _state.update { it.copy(phase = VideoPhase.FAILED, task = null, error = t.message ?: "analysis") }
            }
        }
    }

    fun setOptions(transform: (VideoOptions) -> VideoOptions) = _state.update { it.copy(options = transform(it.options)) }

    fun downloadModels() {
        if (_state.value.busy) return
        job = viewModelScope.launch {
            _state.update { it.copy(task = VideoTransferUiState.Task.MODELS, progress = 0f) }
            val ok = engine.models.ensure { done, total -> _state.update { it.copy(progress = if (total > 0) done.toFloat() / total else 0f, progressText = "${done / 1_000_000} MB") } }
            _state.update { it.copy(task = null, progressText = null, modelsAvailable = engine.models.allAvailable, error = if (ok) null else "models_download") }
        }
    }

    fun renderPreview(shape: VideoShapeSettings, videoPath: String) = render(shape, videoPath, preview = true)
    fun export(shape: VideoShapeSettings, videoPath: String) = render(shape, videoPath, preview = false)

    private fun render(shape: VideoShapeSettings, videoPath: String, preview: Boolean) {
        val p = profile ?: return
        if (_state.value.busy) return
        cancelRequested = false
        val options = _state.value.options
        val config = VideoRenderConfig(
            shape, if (preview) ProcessingQuality.PREVIEW else options.exportQuality,
            if (preview) minOf(options.tracking, TrackingQuality.BALANCED) else options.tracking,
            options.occlusion, options.smoothing.toDouble(),
            if (options.appearance) appearance else null,
            appearanceSettings
        )
        job = viewModelScope.launch {
            val task = if (preview) VideoTransferUiState.Task.PREVIEW else VideoTransferUiState.Task.EXPORT
            _state.update { it.copy(task = task, phase = VideoPhase.TRACKING, progress = 0f, liveStats = null, error = null, savedToGallery = false) }
            val out = if (preview) engine.previewFile() else engine.exportFile()
            try {
                val result = engine.render(videoPath, p, config, out, { cancelRequested }) { prog, stats ->
                    _state.update { it.copy(phase = if (stats.framesProcessed < 3) VideoPhase.TRACKING else VideoPhase.PROCESSING, progress = prog.fraction.toFloat(), liveStats = stats) }
                }
                when (result) {
                    is VideoRenderResult.Completed -> {
                        val rv = RenderedVideo(result.file, result.width, result.height, result.stats, shape, options, result.occlusionUsed, result.downscaledForMemory)
                        if (preview) {
                            _state.update { it.copy(phase = VideoPhase.COMPLETED, task = null, preview = rv, liveStats = result.stats) }
                        } else {
                            _state.update { it.copy(phase = VideoPhase.RENDERING, progress = 1f) }
                            try {
                                engine.saveToGallery(result.file)
                                _state.update { it.copy(phase = VideoPhase.COMPLETED, task = null, export = rv, savedToGallery = true, liveStats = result.stats) }
                            } catch (e: Exception) {
                                _state.update { it.copy(phase = VideoPhase.FAILED, task = null, export = rv, error = "gallery") }
                            }
                        }
                    }
                    is VideoRenderResult.Cancelled -> _state.update { it.copy(phase = VideoPhase.CANCELLED, task = null, liveStats = result.stats) }
                    is VideoRenderResult.Failed -> _state.update { it.copy(phase = VideoPhase.FAILED, task = null, error = result.reason, liveStats = result.stats) }
                }
            } catch (c: CancellationException) {
                out.delete(); throw c
            }
        }
    }

    fun cancel() {
        cancelRequested = true
        if (_state.value.task == VideoTransferUiState.Task.ANALYZE || _state.value.task == VideoTransferUiState.Task.MODELS) {
            job?.cancel()
            _state.update { it.copy(task = null, phase = VideoPhase.CANCELLED) }
        }
    }

    fun dismissError() = _state.update { it.copy(error = null) }

    override fun onCleared() {
        cancelRequested = true
        job?.cancel()
    }
}

class VideoTransferViewModelFactory(private val app: Application) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T = VideoTransferViewModel(app) as T
}
