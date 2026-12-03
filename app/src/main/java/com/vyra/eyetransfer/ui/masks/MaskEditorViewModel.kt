package com.vyra.eyetransfer.ui.masks

import android.app.Application
import android.graphics.Bitmap
import androidx.annotation.StringRes
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.vyra.eyetransfer.R
import com.vyra.eyetransfer.core.geometry.Coordinates
import com.vyra.eyetransfer.core.imageprocessing.ImageMemoryException
import com.vyra.eyetransfer.core.imageprocessing.ProcessingImageLoader
import com.vyra.eyetransfer.core.masks.MaskBuilder
import com.vyra.eyetransfer.core.masks.MaskEditor
import com.vyra.eyetransfer.core.masks.MaskHistory
import com.vyra.eyetransfer.core.masks.MaskPreview
import com.vyra.eyetransfer.core.masks.MaskRasterizer
import com.vyra.eyetransfer.data.masks.BitmapLumaSampler
import com.vyra.eyetransfer.data.masks.MaskLoadResult
import com.vyra.eyetransfer.data.masks.MaskStore
import com.vyra.eyetransfer.data.masks.SourceFingerprint
import com.vyra.eyetransfer.data.masks.toFingerprint
import com.vyra.eyetransfer.domain.analysis.FaceFeatures
import com.vyra.eyetransfer.domain.masks.Pt
import com.vyra.eyetransfer.domain.masks.EditTarget
import com.vyra.eyetransfer.domain.masks.IntRect
import com.vyra.eyetransfer.domain.masks.MaskBuildResult
import com.vyra.eyetransfer.domain.masks.MaskFailure
import com.vyra.eyetransfer.domain.masks.MaskSet
import com.vyra.eyetransfer.domain.masks.RegionId
import com.vyra.eyetransfer.domain.masks.RegionKind
import com.vyra.eyetransfer.domain.models.SourceImage
import com.vyra.eyetransfer.ui.UiText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

enum class EditTool { MOVE, SCALE, RESHAPE }

/** Translucent colour picture of the selected region's masks, positioned by [rect] in oriented pixels. */
class MaskPreviewState(val bitmap: ImageBitmap, val rect: IntRect)

data class MaskEditorUiState(
    val busy: UiText? = null,
    val history: MaskHistory? = null,
    val detected: MaskSet? = null,
    val savedSnapshot: MaskSet? = null,
    val restoredFromDisk: Boolean = false,
    val selected: RegionId = RegionId.LEFT_EYE,
    val target: EditTarget = EditTarget.SHAPE,
    val tool: EditTool = EditTool.MOVE,
    val selectedPoint: Int? = null,
    val softRadius: Int = 2,
    val preview: MaskPreviewState? = null,
    val message: UiText? = null,
    val failure: UiText? = null
) {
    val masks: MaskSet? get() = history?.present
    val dirty: Boolean get() = masks != null && masks != savedSnapshot
}

/**
 * Prepares, edits and saves the masks of the Reference Photo. All heavy work (decoding, hashing,
 * rasterizing, PNG writing) runs off the main thread; the original photo is only read.
 */
class MaskEditorViewModel(
    app: Application,
    private val store: MaskStore = MaskStore(File(app.filesDir, "eye_masks"))
) : AndroidViewModel(app) {

    private val _state = MutableStateFlow(MaskEditorUiState())
    val state: StateFlow<MaskEditorUiState> = _state

    private val ioMutex = Mutex()
    private var openedFor: String? = null
    private var gestureBase: MaskSet? = null

    /**
     * Identity (SHA-256 + size + EXIF) of the photo the masks in [state] were opened for. Saving
     * re-hashes the photo and refuses to write if it is not the same file, so masks can never be stored
     * under a different photo's fingerprint.
     */
    @Volatile
    private var boundSource: SourceFingerprint? = null

    /** Loads saved masks for this exact photo, or builds them from the detection result [features]. Idempotent per photo + detection. */
    fun openIfNeeded(image: SourceImage, features: FaceFeatures) {
        val key = "${image.filePath}|${image.sizeBytes}|${System.identityHashCode(features)}"
        if (openedFor == key) return
        openedFor = key
        // A different photo or detection: drop the old masks at once so they can never be saved for it.
        gestureBase = null
        boundSource = null
        _state.value = MaskEditorUiState(busy = UiText(R.string.status_preparing_masks))
        viewModelScope.launch {
            try {
                val (fingerprint, loaded) = withContext(Dispatchers.IO) {
                    ioMutex.withLock {
                        val fp = image.toFingerprint()
                        fp to store.load(fp)
                    }
                }
                boundSource = fingerprint
                if (loaded is MaskLoadResult.Loaded) {
                    _state.update {
                        MaskEditorUiState(
                            history = MaskHistory(loaded.document.current), detected = loaded.document.detected,
                            savedSnapshot = loaded.document.current, restoredFromDisk = true,
                            message = UiText(R.string.msg_masks_restored)
                        )
                    }
                } else {
                    val note = when (loaded) {
                        is MaskLoadResult.SourceChanged -> UiText(R.string.msg_masks_other_photo)
                        is MaskLoadResult.Unusable -> UiText(if (loaded.newerVersion) R.string.msg_masks_newer else R.string.msg_masks_damaged)
                        else -> null
                    }
                    buildFresh(image, features, note)
                }
            } catch (c: CancellationException) {
                openedFor = null
                throw c
            } catch (t: Throwable) {
                openedFor = null
                _state.update { it.copy(busy = null, failure = UiText(R.string.err_masks_failed)) }
            }
        }
    }

    /** Throws the edits away and rebuilds everything from the current detection (undo still works). */
    fun rebuildFromDetection(image: SourceImage, features: FaceFeatures) {
        if (!begin(UiText(R.string.status_preparing_masks))) return
        viewModelScope.launch {
            try {
                buildFresh(image, features, null, keepHistory = true)
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                _state.update { it.copy(busy = null, failure = UiText(R.string.err_masks_failed)) }
            }
        }
    }

    private suspend fun buildFresh(image: SourceImage, features: FaceFeatures, note: UiText?, keepHistory: Boolean = false) {
        val result = withContext(Dispatchers.Default) {
            var bitmap: Bitmap? = null
            try {
                // Pixels for the pupil measurement only. A failed load just means "pupil not measured".
                val sampler = try {
                    val p = ProcessingImageLoader.load(image, MASK_SAMPLE_LONG_SIDE)
                    bitmap = p.bitmap
                    // A bitmap whose shape differs from the oriented photo must not be used for pixel lookups.
                    if (Coordinates.aspectMatches(p.bitmap.width, p.bitmap.height, image.width, image.height)) {
                        BitmapLumaSampler(p.bitmap, image.width, image.height)
                    } else {
                        null
                    }
                } catch (e: ImageMemoryException) {
                    null
                } catch (e: OutOfMemoryError) {
                    null
                }
                MaskBuilder.build(features, sampler)
            } finally {
                bitmap?.let { if (!it.isRecycled) it.recycle() }
            }
        }
        when (result) {
            is MaskBuildResult.Success -> _state.update { s ->
                val history = if (keepHistory && s.history != null) s.history.push(result.masks) else MaskHistory(result.masks)
                s.copy(
                    busy = null, history = history, detected = result.masks, restoredFromDisk = false,
                    savedSnapshot = if (keepHistory) s.savedSnapshot else null,
                    preview = null, selectedPoint = null, failure = null, message = note
                )
            }
            is MaskBuildResult.Failure -> _state.update {
                it.copy(busy = null, failure = UiText(failureRes(result.reason)), message = null)
            }
        }
    }

    // ---- selection ----------------------------------------------------------------------------------

    fun selectRegion(id: RegionId) {
        endGesture()
        _state.update { it.copy(selected = id, target = EditTarget.SHAPE, selectedPoint = null, preview = null) }
    }

    fun selectTarget(target: EditTarget) {
        endGesture()
        _state.update {
            it.copy(target = target, selectedPoint = null, tool = if (target != EditTarget.SHAPE && it.tool == EditTool.RESHAPE) EditTool.MOVE else it.tool)
        }
    }

    fun selectTool(tool: EditTool) {
        endGesture()
        _state.update {
            // Reshaping control points only makes sense for the outline, not for the iris/pupil circles.
            it.copy(tool = tool, target = if (tool == EditTool.RESHAPE) EditTarget.SHAPE else it.target, selectedPoint = null)
        }
    }

    fun selectPoint(index: Int?) = _state.update { it.copy(selectedPoint = index) }
    fun setSoftRadius(r: Int) = _state.update { it.copy(softRadius = r.coerceIn(0, 6)) }

    // ---- gestures (one history step per gesture) ----------------------------------------------------

    fun beginGesture() {
        endGesture() // a gesture still open (e.g. a slider) is closed as its own step, never lost
        gestureBase = _state.value.history?.present
    }

    /** [totalDx]/[totalDy]: image pixels travelled since [beginGesture]. */
    fun dragTranslateTo(totalDx: Float, totalDy: Float) =
        fromBase { s, base -> MaskEditor.translate(base, s.selected, s.target, totalDx, totalDy) }

    /** [sx]/[sy]: total scale factors since [beginGesture]. */
    fun dragScaleTo(sx: Float, sy: Float) =
        fromBase { s, base -> MaskEditor.scale(base, s.selected, s.target, sx, sy) }

    /** [to]: where the dragged control point should be now (image pixels). */
    fun dragPoint(index: Int, to: Pt) =
        fromBase { s, base -> MaskEditor.movePoint(base, s.selected, index, to, s.softRadius) }

    fun endGesture() {
        val base = gestureBase ?: return
        gestureBase = null
        _state.update { s ->
            val h = s.history ?: return@update s
            val closed = h.commit(base)
            if (closed === h) s else s.copy(history = closed)
        }
    }

    /**
     * Computes the live result from the set that existed when the gesture began, not from the previous
     * frame: the outcome depends only on the finger position, so a rejected frame (outline would cross
     * itself, ...) is simply skipped and the next acceptable frame is exact, with no accumulated error.
     * Without [beginGesture] nothing happens, so an edit can never bypass the history.
     */
    private inline fun fromBase(crossinline op: (MaskEditorUiState, MaskSet) -> MaskSet?) {
        val base = gestureBase ?: return
        _state.update { s ->
            val h = s.history ?: return@update s
            val next = op(s, base) ?: return@update s // rejected edit: keep the last accepted state
            if (next == h.present) s else s.copy(history = h.live(next), preview = null)
        }
    }

    // ---- discrete edits (one history step each) -----------------------------------------------------

    fun addPoint() = discrete { s, m -> s.selectedPoint?.let { MaskEditor.insertPointAfter(m, s.selected, it) } }

    fun removePoint() {
        discrete { s, m -> s.selectedPoint?.let { MaskEditor.removePoint(m, s.selected, it) } }
        _state.update { it.copy(selectedPoint = null) }
    }

    /** Slider edits: [commit] = false while dragging (one history step is closed by commit = true). */
    fun setParams(lidBand: Float? = null, surround: Float? = null, softness: Float? = null, commit: Boolean) {
        if (commit) {
            endGesture()
            return
        }
        if (gestureBase == null) beginGesture()
        _state.update { s ->
            val h = s.history ?: return@update s
            if (s.selected.kind != RegionKind.EYE) return@update s
            val p = h.present.eye(s.selected).params
            val next = MaskEditor.withParams(
                h.present, s.selected,
                p.copy(lidBandRatio = lidBand ?: p.lidBandRatio, surroundRatio = surround ?: p.surroundRatio, edgeSoftnessPx = softness ?: p.edgeSoftnessPx)
            ) ?: return@update s
            s.copy(history = h.copy(present = next), preview = null)
        }
    }

    fun resetSelectedRegion() = discrete { s, m -> s.detected?.let { MaskEditor.resetRegion(m, s.selected, it) } }

    private inline fun discrete(crossinline op: (MaskEditorUiState, MaskSet) -> MaskSet?) {
        endGesture()
        _state.update { s ->
            val h = s.history ?: return@update s
            val next = op(s, h.present) ?: return@update s
            s.copy(history = h.push(next), preview = null)
        }
    }

    fun undo() {
        endGesture()
        _state.update { s -> s.history?.let { s.copy(history = it.undo(), preview = null, selectedPoint = null) } ?: s }
    }

    fun redo() {
        endGesture()
        _state.update { s -> s.history?.let { s.copy(history = it.redo(), preview = null, selectedPoint = null) } ?: s }
    }

    // ---- preview and save ---------------------------------------------------------------------------

    /** Renders the selected region's masks as a coloured overlay so the segmentation can be judged by eye. */
    fun showPreview() {
        val s = _state.value
        val masks = s.masks ?: return
        if (s.busy != null) return
        val id = s.selected
        begin(UiText(R.string.status_rendering_masks))
        viewModelScope.launch {
            try {
                val image = withContext(Dispatchers.Default) {
                    if (id.kind == RegionKind.EYE) {
                        MaskPreview.eye(MaskRasterizer.eyeLayers(masks.eye(id), masks.imageWidth, masks.imageHeight))
                    } else {
                        MaskPreview.shape(MaskRasterizer.shapeLayer(masks.shapeMask(id).shape, masks.imageWidth, masks.imageHeight))
                    }
                }
                val preview = image?.let {
                    val bmp = Bitmap.createBitmap(it.argb, it.rect.width, it.rect.height, Bitmap.Config.ARGB_8888)
                    MaskPreviewState(bmp.asImageBitmap(), it.rect)
                }
                _state.update { it.copy(busy = null, preview = preview, message = if (preview == null) UiText(R.string.msg_mask_empty) else null) }
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                _state.update { it.copy(busy = null, failure = UiText(if (t is OutOfMemoryError) R.string.err_memory else R.string.err_masks_failed)) }
            }
        }
    }

    fun hidePreview() = _state.update { it.copy(preview = null) }

    /** Writes the mask PNGs and masks.json for the photo [image]. */
    fun save(image: SourceImage) {
        endGesture()
        val s = _state.value
        val masks = s.masks ?: return
        val detected = s.detected ?: masks
        val bound = boundSource ?: return
        if (!begin(UiText(R.string.status_saving_masks))) return
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    ioMutex.withLock {
                        val now = image.toFingerprint()
                        if (!now.sameSourceAs(bound)) throw WrongPhotoException()
                        store.save(now, masks, detected)
                    }
                }
                _state.update { it.copy(busy = null, savedSnapshot = masks, message = UiText(R.string.msg_masks_saved)) }
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                val res = when (t) {
                    is OutOfMemoryError -> R.string.err_memory
                    is WrongPhotoException -> R.string.err_masks_wrong_photo
                    else -> R.string.err_masks_save_failed
                }
                _state.update { it.copy(busy = null, failure = UiText(res)) }
            }
        }
    }

    fun dismissMessage() = _state.update { it.copy(message = null, failure = null) }

    private fun begin(message: UiText): Boolean {
        var started = false
        _state.update { s ->
            if (s.busy != null) s else { started = true; s.copy(busy = message, failure = null, message = null) }
        }
        return started
    }

    @StringRes
    private fun failureRes(f: MaskFailure): Int = when (f) {
        MaskFailure.DEGENERATE_EYE -> R.string.err_masks_eye
        MaskFailure.DEGENERATE_BROW -> R.string.err_masks_brow
        MaskFailure.DEGENERATE_NOSE_BRIDGE -> R.string.err_masks_nose
    }

    /** The photo on disk is not the one the open masks belong to. */
    private class WrongPhotoException : Exception()

    private companion object {
        const val MASK_SAMPLE_LONG_SIDE = 2048
    }
}

class MaskEditorViewModelFactory(private val app: Application) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T = MaskEditorViewModel(app) as T
}
