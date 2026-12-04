package com.vyra.eyetransfer.data.transfer

import com.vyra.eyetransfer.domain.appearance.AppearanceSettings
import com.vyra.eyetransfer.domain.appearance.FaceAppearanceRenderer
import com.vyra.eyetransfer.domain.appearance.ReferenceAppearance

import android.content.Context
import android.graphics.Bitmap
import com.vyra.eyetransfer.core.geometry.Coordinates
import com.vyra.eyetransfer.core.imageprocessing.ImageMemoryException
import com.vyra.eyetransfer.core.imageprocessing.ProcessingImageLoader
import com.vyra.eyetransfer.core.imageprocessing.SampleSize
import com.vyra.eyetransfer.data.analysis.MediaPipeFaceAnalyzer
import com.vyra.eyetransfer.data.masks.MaskStore
import com.vyra.eyetransfer.domain.analysis.AnalysisFailure
import com.vyra.eyetransfer.domain.analysis.AnalysisResult
import com.vyra.eyetransfer.domain.analysis.EyeSide
import com.vyra.eyetransfer.domain.analysis.FaceFeatures
import com.vyra.eyetransfer.domain.analysis.SourceImageAnalyzer
import com.vyra.eyetransfer.domain.eyeanalysis.EyeAnalyzer
import com.vyra.eyetransfer.domain.eyeanalysis.FaceEyeAnalysis
import com.vyra.eyetransfer.domain.eyeshape.ComposedFace
import com.vyra.eyetransfer.domain.eyeshape.EyeAdjustments
import com.vyra.eyetransfer.domain.eyeshape.EyeReshapePlanner
import com.vyra.eyetransfer.domain.eyeshape.EyeShapeComposer
import com.vyra.eyetransfer.domain.eyeshape.GazeMode
import com.vyra.eyetransfer.domain.eyeshape.TransferMode
import com.vyra.eyetransfer.domain.models.InvalidImageException
import com.vyra.eyetransfer.domain.models.SourceImage
import com.vyra.eyetransfer.domain.transfer.EyeRenderReport
import com.vyra.eyetransfer.domain.transfer.EyeTransferEngine
import com.vyra.eyetransfer.domain.transfer.EyeWarpPlan
import com.vyra.eyetransfer.domain.transfer.FaceGeometryPx
import com.vyra.eyetransfer.domain.transfer.PixelPatch
import com.vyra.eyetransfer.domain.transfer.PixelRect
import com.vyra.eyetransfer.domain.transfer.PlanResult
import com.vyra.eyetransfer.domain.transfer.ReferenceScale
import com.vyra.eyetransfer.domain.transfer.TransferFailure
import com.vyra.eyetransfer.domain.transfer.TransferParams
import com.vyra.eyetransfer.domain.transfer.TransferValidator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import kotlin.coroutines.coroutineContext
import kotlin.math.max
import kotlin.math.roundToInt

enum class PhotoRole { REFERENCE, TARGET }

enum class TransferStage { CHECKING, DETECTING_REFERENCE, DETECTING_TARGET, ALIGNING, RENDERING, SAVING, MEASURING }

/** PREVIEW is used for interactive updates, FULL for the image saved to the gallery. */
enum class RenderQuality(val maxLongSide: Int) { PREVIEW(2048), FULL(6144) }

/** Everything the user can set. Defaults = fully automatic result. */
data class ReshapeSettings(
    val mode: TransferMode = TransferMode.SHAPE,
    val gaze: GazeMode = GazeMode.CENTER,
    val adjustments: EyeAdjustments = EyeAdjustments(),
    /** Legacy patch parameters (kept for the eye analysis screen). */
    val appearance: TransferParams = TransferParams(),
    /** Full eye + eyebrow appearance transfer (SHAPE_AND_APPEARANCE mode). */
    val appearanceSettings: AppearanceSettings = AppearanceSettings()
)

sealed interface TransferError {
    data class Detection(val photo: PhotoRole, val reason: AnalysisFailure) : TransferError
    data class Rejected(val reason: TransferFailure) : TransferError
    data class Unreadable(val photo: PhotoRole) : TransferError
    data object OutOfMemory : TransferError
    data object SaveFailed : TransferError
}

/** A finished result. The rendered image is only on disk; previews are display-sized. */
class TransferOutput(
    val file: File,
    val width: Int,
    val height: Int,
    val quality: RenderQuality,
    val before: Bitmap,
    val after: Bitmap,
    val eyes: List<EyeRenderReport>,
    val composed: ComposedFace,
    /** Planned final geometry in pixels of the rendered image. */
    val finalGeometry: FaceGeometryPx,
    /** Measurements of the planned geometry. */
    val plannedAnalysis: FaceEyeAnalysis?,
    /** Face Landmarker run again on the processed photo (null if it found no reliable face). */
    val measuredFeatures: FaceFeatures?,
    val measuredAnalysis: FaceEyeAnalysis?
)

sealed interface TransferOutcome {
    class Success(val output: TransferOutput) : TransferOutcome
    data class Failure(val error: TransferError) : TransferOutcome
}

/**
 * Advanced eye transfer, Android side. Separate components:
 * face analysis ([SourceImageAnalyzer] + [EyeAnalyzer]), geometry ([EyeShapeComposer]),
 * eye transformation ([EyeReshapePlanner]) and final blending ([EyeTransferEngine]).
 * Detections are cached per stored photo, so manual adjustments re-render without re-detecting.
 * Original photos are only read; results go to [TransferResultStore].
 */
class PhotoEyeTransferProcessor(
    context: Context,
    private val analyzer: SourceImageAnalyzer = MediaPipeFaceAnalyzer(context),
    private val store: TransferResultStore = TransferResultStore(File(context.filesDir, TransferResultStore.DIRECTORY))
) {
    private val mutex = Mutex()
    private val cacheLock = Any()
    private val cache = LinkedHashMap<String, FaceFeatures>()

    private fun key(i: SourceImage) = "${i.filePath}|${i.sizeBytes}|${i.width}x${i.height}"

    /** Face Landmarker on one photo (EXIF-oriented); successful results are cached. */
    suspend fun analyze(image: SourceImage): AnalysisResult {
        synchronized(cacheLock) { cache[key(image)] }?.let { return AnalysisResult.Success(it) }
        val r = analyzer.analyze(image)
        if (r is AnalysisResult.Success) synchronized(cacheLock) {
            cache[key(image)] = r.features
            while (cache.size > 6) cache.remove(cache.keys.first())
        }
        return r
    }

    suspend fun process(
        reference: SourceImage,
        target: SourceImage,
        settings: ReshapeSettings,
        quality: RenderQuality,
        onStage: (TransferStage) -> Unit
    ): TransferOutcome = mutex.withLock {
        try {
            run(reference, target, settings, quality, onStage)
        } catch (c: CancellationException) {
            throw c
        } catch (e: ImageMemoryException) {
            TransferOutcome.Failure(TransferError.OutOfMemory)
        } catch (e: OutOfMemoryError) {
            TransferOutcome.Failure(TransferError.OutOfMemory)
        }
    }

    private suspend fun run(
        reference: SourceImage,
        target: SourceImage,
        settings: ReshapeSettings,
        quality: RenderQuality,
        onStage: (TransferStage) -> Unit
    ): TransferOutcome {
        onStage(TransferStage.CHECKING)
        val same = withContext(Dispatchers.IO) {
            reference.filePath == target.filePath ||
                (File(reference.filePath).length() == File(target.filePath).length() &&
                    MaskStore.sha256(File(reference.filePath)) == MaskStore.sha256(File(target.filePath)))
        }
        if (same) return reject(TransferFailure.SAME_PHOTO)
        onStage(TransferStage.DETECTING_REFERENCE)
        val refF = when (val r = analyze(reference)) {
            is AnalysisResult.Success -> r.features
            is AnalysisResult.Failure -> return TransferOutcome.Failure(TransferError.Detection(PhotoRole.REFERENCE, r.reason))
        }
        onStage(TransferStage.DETECTING_TARGET)
        val tgtF = when (val r = analyze(target)) {
            is AnalysisResult.Success -> r.features
            is AnalysisResult.Failure -> return TransferOutcome.Failure(TransferError.Detection(PhotoRole.TARGET, r.reason))
        }
        TransferValidator.validate(refF, tgtF)?.let { return reject(it) }
        val rendered = withContext(Dispatchers.Default) { render(reference, target, refF, tgtF, settings, quality, onStage) }
        if (rendered !is TransferOutcome.Success) return rendered
        // Measure the result with the same detector.
        onStage(TransferStage.MEASURING)
        val o = rendered.output
        val resultImage = SourceImage(
            filePath = o.file.absolutePath, displayName = o.file.name, width = o.width, height = o.height,
            storedWidth = o.width, storedHeight = o.height, exifOrientation = 1,
            sizeBytes = o.file.length(), mimeType = "image/jpeg", formatLabel = "JPEG"
        )
        val measured = (analyzer.analyze(resultImage) as? AnalysisResult.Success)?.features
        return TransferOutcome.Success(
            TransferOutput(
                o.file, o.width, o.height, o.quality, o.before, o.after, o.eyes, o.composed, o.finalGeometry,
                o.plannedAnalysis, measured, measured?.let { EyeAnalyzer.analyze(it) }
            )
        )
    }

    private suspend fun render(
        reference: SourceImage,
        target: SourceImage,
        refF: FaceFeatures,
        tgtF: FaceFeatures,
        settings: ReshapeSettings,
        quality: RenderQuality,
        onStage: (TransferStage) -> Unit
    ): TransferOutcome {
        onStage(TransferStage.ALIGNING)
        val tgtBitmap = try {
            loadMutableTarget(target, quality.maxLongSide)
        } catch (e: InvalidImageException) {
            return TransferOutcome.Failure(TransferError.Unreadable(PhotoRole.TARGET))
        }
        try {
            val w = tgtBitmap.width
            val h = tgtBitmap.height
            if (!Coordinates.aspectMatches(w, h, target.width, target.height)) {
                return TransferOutcome.Failure(TransferError.Detection(PhotoRole.TARGET, AnalysisFailure.ORIENTATION_MISMATCH))
            }
            val tgtGeom = FaceGeometryPx.from(tgtF, w, h)
            val refFull = FaceGeometryPx.from(refF, reference.width, reference.height)
            val composed = EyeShapeComposer.compose(
                tgtGeom, tgtF.headPose, refFull, refF.headPose, settings.adjustments, settings.gaze
            ) ?: return reject(TransferFailure.INCONSISTENT_LANDMARKS)
            if (settings.mode == TransferMode.SHAPE_AND_APPEARANCE) {
                return renderAppearance(reference, refF, tgtF, tgtBitmap, tgtGeom, composed, settings, quality, onStage)
            }
            val sides = listOf(EyeSide.RIGHT, EyeSide.LEFT)
            val splitX = (tgtGeom.leftEye.innerCorner.x + tgtGeom.rightEye.innerCorner.x) / 2

            val plans = ArrayList<EyeWarpPlan>(2)
            val sources = HashMap<EyeSide, PixelPatch>()
            var params = TransferParams(strength = 1f, matchColor = false, matchTexture = false)
            if (settings.mode == TransferMode.SHAPE) {
                for (side in sides) {
                    val eyeCenterX = (tgtGeom.eye(side).innerCorner.x + tgtGeom.eye(side).outerCorner.x) / 2
                    when (val p = EyeReshapePlanner.planShape(composed.eye(side).geometry, tgtGeom.eye(side), w, h, splitX, eyeCenterX < splitX)) {
                        is PlanResult.Success -> plans += p.plan
                        is PlanResult.Failure -> return reject(p.reason)
                    }
                }
                // Read every source region before anything is written.
                for (plan in plans) sources[plan.side] = copyPatch(tgtBitmap, plan.referenceRoi)
            } else {
                params = settings.appearance
                val targetEyeOut = minOf(tgtGeom.leftEye.width, tgtGeom.rightEye.width)
                val refSample = ReferenceScale.sampleSize(minOf(refFull.leftEye.width, refFull.rightEye.width), targetEyeOut)
                val refBitmap = try {
                    ProcessingImageLoader.load(reference, ReferenceScale.maxLongSideFor(reference.width, reference.height, refSample)).bitmap
                } catch (e: InvalidImageException) {
                    return TransferOutcome.Failure(TransferError.Unreadable(PhotoRole.REFERENCE))
                }
                try {
                    if (!Coordinates.aspectMatches(refBitmap.width, refBitmap.height, reference.width, reference.height)) {
                        return TransferOutcome.Failure(TransferError.Detection(PhotoRole.REFERENCE, AnalysisFailure.ORIENTATION_MISMATCH))
                    }
                    val refGeom = FaceGeometryPx.from(refF, refBitmap.width, refBitmap.height)
                    for (side in sides) {
                        when (val p = EyeReshapePlanner.planAppearance(
                            composed.eye(side).geometry, tgtGeom.eye(side), refGeom.eye(side), w, h, refBitmap.width, refBitmap.height
                        )) {
                            is PlanResult.Success -> plans += p.plan
                            is PlanResult.Failure -> return reject(p.reason)
                        }
                    }
                    if (overlap(plans[0].targetRoi, plans[1].targetRoi)) return reject(TransferFailure.INCONSISTENT_LANDMARKS)
                    for (plan in plans) sources[plan.side] = copyPatch(refBitmap, plan.referenceRoi)
                } finally {
                    refBitmap.recycle()
                }
            }
            coroutineContext.ensureActive()

            onStage(TransferStage.RENDERING)
            val before = scaledPreview(tgtBitmap)
            val reports = ArrayList<EyeRenderReport>(2)
            for (plan in plans) {
                coroutineContext.ensureActive()
                val patch = copyPatch(tgtBitmap, plan.targetRoi)
                reports += EyeTransferEngine.render(plan, patch, sources.getValue(plan.side), params)
                tgtBitmap.setPixels(patch.pixels, 0, plan.targetRoi.width, plan.targetRoi.left, plan.targetRoi.top, plan.targetRoi.width, plan.targetRoi.height)
            }
            sources.clear()
            val after = scaledPreview(tgtBitmap)

            onStage(TransferStage.SAVING)
            val file = try {
                withContext(Dispatchers.IO) {
                    store.save { out ->
                        if (!tgtBitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)) throw IOException("JPEG encoding failed")
                    }
                }
            } catch (e: IOException) {
                before.recycle(); after.recycle()
                return TransferOutcome.Failure(TransferError.SaveFailed)
            }
            val finalGeom = composed.geometry(w, h)
            return TransferOutcome.Success(
                TransferOutput(
                    file, w, h, quality, before, after, reports, composed, finalGeom,
                    EyeAnalyzer.analyze(finalGeom, tgtF.headPose), null, null
                )
            )
        } finally {
            tgtBitmap.recycle()
        }
    }

    /**
     * Full appearance transfer: the Reference eyes (lids, lashes, sclera, iris) and brows are
     * rebuilt on the Target by the anatomical engine; the Target brows are removed and the skin
     * under them is inpainted. Pose, light and skin texture stay the Target's.
     */
    private suspend fun renderAppearance(
        reference: SourceImage,
        refF: FaceFeatures,
        tgtF: FaceFeatures,
        tgtBitmap: Bitmap,
        tgtGeom: FaceGeometryPx,
        composed: ComposedFace,
        settings: ReshapeSettings,
        quality: RenderQuality,
        onStage: (TransferStage) -> Unit
    ): TransferOutcome {
        val w = tgtBitmap.width
        val h = tgtBitmap.height
        val refFull = FaceGeometryPx.from(refF, reference.width, reference.height)
        val targetEyeOut = minOf(tgtGeom.leftEye.width, tgtGeom.rightEye.width)
        val refSample = ReferenceScale.sampleSize(minOf(refFull.leftEye.width, refFull.rightEye.width), targetEyeOut)
        val refBitmap = try {
            ProcessingImageLoader.load(reference, ReferenceScale.maxLongSideFor(reference.width, reference.height, refSample)).bitmap
        } catch (e: InvalidImageException) {
            return TransferOutcome.Failure(TransferError.Unreadable(PhotoRole.REFERENCE))
        }
        val refAppearance = try {
            if (!Coordinates.aspectMatches(refBitmap.width, refBitmap.height, reference.width, reference.height)) {
                return TransferOutcome.Failure(TransferError.Detection(PhotoRole.REFERENCE, AnalysisFailure.ORIENTATION_MISMATCH))
            }
            val refGeom = FaceGeometryPx.from(refF, refBitmap.width, refBitmap.height)
            ReferenceAppearance.build(BitmapSurface(refBitmap), refGeom, refF.headPose)
        } finally {
            refBitmap.recycle()
        } ?: return reject(TransferFailure.INCONSISTENT_LANDMARKS)
        coroutineContext.ensureActive()

        onStage(TransferStage.RENDERING)
        val before = scaledPreview(tgtBitmap)
        val renderer = FaceAppearanceRenderer(refAppearance)
        val eyes = mapOf(EyeSide.LEFT to composed.left.geometry, EyeSide.RIGHT to composed.right.geometry)
        val weights = mapOf(EyeSide.LEFT to 1.0, EyeSide.RIGHT to 1.0)
        renderer.render(BitmapSurface(tgtBitmap), tgtGeom, tgtF.headPose, eyes, weights, settings.appearanceSettings)
        val after = scaledPreview(tgtBitmap)

        onStage(TransferStage.SAVING)
        val file = try {
            withContext(Dispatchers.IO) {
                store.save { out ->
                    if (!tgtBitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)) throw IOException("JPEG encoding failed")
                }
            }
        } catch (e: IOException) {
            before.recycle(); after.recycle()
            return TransferOutcome.Failure(TransferError.SaveFailed)
        }
        val finalGeom = composed.geometry(w, h)
        return TransferOutcome.Success(
            TransferOutput(
                file, w, h, quality, before, after, emptyList(), composed, finalGeom,
                EyeAnalyzer.analyze(finalGeom, tgtF.headPose), null, null
            )
        )
    }

    private fun overlap(a: PixelRect, b: PixelRect) = a.left < b.right && b.left < a.right && a.top < b.bottom && b.top < a.bottom

    private fun copyPatch(bitmap: Bitmap, rect: PixelRect): PixelPatch {
        val px = IntArray(rect.width * rect.height)
        bitmap.getPixels(px, 0, rect.width, rect.left, rect.top, rect.width, rect.height)
        return PixelPatch(rect, px)
    }

    /** Target (EXIF applied, long side <= [maxSide]) as a mutable bitmap; one smaller attempt on low memory. */
    private fun loadMutableTarget(target: SourceImage, maxSide: Int): Bitmap {
        var limit = maxSide
        repeat(2) { attempt ->
            val decoded = ProcessingImageLoader.load(target, limit).bitmap
            if (decoded.isMutable) return decoded
            try {
                val copy = decoded.copy(Bitmap.Config.ARGB_8888, true)
                decoded.recycle()
                if (copy != null) return copy
            } catch (oom: OutOfMemoryError) {
                decoded.recycle()
                if (attempt == 1) throw ImageMemoryException("Not enough memory for the Target photo")
            }
            limit /= 2
        }
        throw ImageMemoryException("Not enough memory for the Target photo")
    }

    private fun scaledPreview(src: Bitmap): Bitmap {
        val long = max(src.width, src.height)
        if (long <= PREVIEW_MAX_SIDE) return src.copy(Bitmap.Config.ARGB_8888, false)
        val s = PREVIEW_MAX_SIDE.toDouble() / long
        return Bitmap.createScaledBitmap(src, (src.width * s).roundToInt().coerceAtLeast(1), (src.height * s).roundToInt().coerceAtLeast(1), true)
    }

    private fun reject(reason: TransferFailure) = TransferOutcome.Failure(TransferError.Rejected(reason))

    companion object {
        const val PREVIEW_MAX_SIDE = 1600
        const val JPEG_QUALITY = 95

        @Suppress("unused")
        private fun predictedSample(target: SourceImage, quality: RenderQuality) =
            SampleSize.calculate(target.width, target.height, quality.maxLongSide)
    }
}
