package com.vyra.eyetransfer.data.transfer

import android.content.Context
import android.graphics.Bitmap
import com.vyra.eyetransfer.core.geometry.Coordinates
import com.vyra.eyetransfer.core.imageprocessing.ImageMemoryException
import com.vyra.eyetransfer.core.imageprocessing.ProcessingImageLoader
import com.vyra.eyetransfer.data.analysis.MediaPipeFaceAnalyzer
import com.vyra.eyetransfer.data.masks.MaskStore
import com.vyra.eyetransfer.domain.analysis.AnalysisFailure
import com.vyra.eyetransfer.domain.analysis.AnalysisResult
import com.vyra.eyetransfer.domain.analysis.EyeSide
import com.vyra.eyetransfer.domain.analysis.FaceFeatures
import com.vyra.eyetransfer.domain.analysis.SourceImageAnalyzer
import com.vyra.eyetransfer.domain.models.InvalidImageException
import com.vyra.eyetransfer.domain.models.SourceImage
import com.vyra.eyetransfer.domain.transfer.EyeRenderReport
import com.vyra.eyetransfer.domain.transfer.EyeTransferEngine
import com.vyra.eyetransfer.domain.transfer.EyeTransferPlanner
import com.vyra.eyetransfer.domain.transfer.EyeWarpPlan
import com.vyra.eyetransfer.domain.transfer.FaceAlignment
import com.vyra.eyetransfer.domain.transfer.FaceGeometryPx
import com.vyra.eyetransfer.domain.transfer.PixelPatch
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

enum class TransferStage { CHECKING, DETECTING_REFERENCE, DETECTING_TARGET, ALIGNING, RENDERING, SAVING }

sealed interface TransferError {
    data class Detection(val photo: PhotoRole, val reason: AnalysisFailure) : TransferError
    data class Rejected(val reason: TransferFailure) : TransferError
    data class Unreadable(val photo: PhotoRole) : TransferError
    data object OutOfMemory : TransferError
    data object SaveFailed : TransferError
}

/** A finished result. The full-resolution image is only on disk; previews are display-sized. */
class TransferOutput(
    val file: File,
    val width: Int,
    val height: Int,
    /** Target before processing, same framing as [after]. */
    val before: Bitmap,
    val after: Bitmap,
    val eyes: List<EyeRenderReport>,
    /** Head tilt difference Reference vs Target, degrees. */
    val faceRotationDegrees: Double,
    /** Reference inter-eye distance / Target inter-eye distance (in their own decoded pixels). */
    val faceScale: Double,
    val referenceSampleSize: Int
)

sealed interface TransferOutcome {
    class Success(val output: TransferOutput) : TransferOutcome
    data class Failure(val error: TransferError) : TransferOutcome
}

/**
 * Photo Eye Transfer, Android side: Reference -> Target.
 *
 * 1. Refuses identical photos (SHA-256 of the stored bytes).
 * 2. Runs the existing MediaPipe Face Landmarker on both photos (EXIF-oriented pixels).
 * 3. Validates the detections ([TransferValidator]).
 * 4. Decodes the Reference only at the resolution the Target eyes need ([ReferenceScale]) and copies
 *    out just the two eye regions; the Reference bitmap is released before the Target is decoded.
 * 5. Decodes the Target (EXIF-oriented, up to [MAX_OUTPUT_LONG_SIDE]), plans and renders each eye on
 *    its region only ([EyeTransferPlanner], [EyeTransferEngine]) and writes the regions back.
 * 6. Saves the JPEG result in its own app-private directory ([TransferResultStore]); the original
 *    Reference and Target files are only read, never written.
 */
class PhotoEyeTransferProcessor(
    context: Context,
    private val analyzer: SourceImageAnalyzer = MediaPipeFaceAnalyzer(context),
    private val store: TransferResultStore = TransferResultStore(File(context.filesDir, TransferResultStore.DIRECTORY))
) {
    private val mutex = Mutex()

    suspend fun process(
        reference: SourceImage,
        target: SourceImage,
        params: TransferParams,
        onStage: (TransferStage) -> Unit
    ): TransferOutcome = mutex.withLock {
        try {
            run(reference, target, params, onStage)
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
        params: TransferParams,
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
        val refFeatures = when (val r = analyzer.analyze(reference)) {
            is AnalysisResult.Success -> r.features
            is AnalysisResult.Failure -> return TransferOutcome.Failure(TransferError.Detection(PhotoRole.REFERENCE, r.reason))
        }
        onStage(TransferStage.DETECTING_TARGET)
        val tgtFeatures = when (val r = analyzer.analyze(target)) {
            is AnalysisResult.Success -> r.features
            is AnalysisResult.Failure -> return TransferOutcome.Failure(TransferError.Detection(PhotoRole.TARGET, r.reason))
        }
        TransferValidator.validate(refFeatures, tgtFeatures)?.let { return reject(it) }

        return withContext(Dispatchers.Default) { render(reference, target, refFeatures, tgtFeatures, params, onStage) }
    }

    private suspend fun render(
        reference: SourceImage,
        target: SourceImage,
        refFeatures: FaceFeatures,
        tgtFeatures: FaceFeatures,
        params: TransferParams,
        onStage: (TransferStage) -> Unit
    ): TransferOutcome {
        onStage(TransferStage.ALIGNING)
        // Size of the Target as it will be decoded (power-of-two sampling, same rule as the decoder).
        val tgtSample = com.vyra.eyetransfer.core.imageprocessing.SampleSize.calculate(target.width, target.height, MAX_OUTPUT_LONG_SIDE)
        val tgtFullGeom = FaceGeometryPx.from(tgtFeatures, target.width, target.height)
        val refFullGeom = FaceGeometryPx.from(refFeatures, reference.width, reference.height)
        val targetEyeOut = minOf(tgtFullGeom.leftEye.width, tgtFullGeom.rightEye.width) / tgtSample
        val refEyeFull = minOf(refFullGeom.leftEye.width, refFullGeom.rightEye.width)
        val refSample = ReferenceScale.sampleSize(refEyeFull, targetEyeOut)

        // --- Reference: decode at the needed scale, copy out only the eye regions, release. ---
        val refBitmap = try {
            ProcessingImageLoader.load(reference, ReferenceScale.maxLongSideFor(reference.width, reference.height, refSample)).bitmap
        } catch (e: InvalidImageException) {
            return TransferOutcome.Failure(TransferError.Unreadable(PhotoRole.REFERENCE))
        }
        val refW = refBitmap.width
        val refH = refBitmap.height
        if (!Coordinates.aspectMatches(refW, refH, reference.width, reference.height)) {
            refBitmap.recycle()
            return TransferOutcome.Failure(TransferError.Detection(PhotoRole.REFERENCE, AnalysisFailure.ORIENTATION_MISMATCH))
        }
        val refGeom = FaceGeometryPx.from(refFeatures, refW, refH)

        // Target geometry at the predicted output size; the real decode size is checked below.
        val predictedW = target.width / tgtSample
        val predictedH = target.height / tgtSample
        var tgtGeom = FaceGeometryPx.from(tgtFeatures, predictedW, predictedH)
        var plans = planBoth(tgtGeom, refGeom, predictedW, predictedH, refW, refH)
        if (plans is PlanOrFailure.Failed) {
            refBitmap.recycle()
            return reject(plans.reason)
        }
        val refPatches = HashMap<EyeSide, PixelPatch>()
        try {
            for (plan in (plans as PlanOrFailure.Planned).plans) refPatches[plan.side] = copyPatch(refBitmap, plan.referenceRoi)
        } finally {
            refBitmap.recycle()
        }
        coroutineContext.ensureActive()

        // --- Target: decode (EXIF applied), make mutable, keep a "before" preview. ---
        onStage(TransferStage.RENDERING)
        val tgtBitmap = try {
            loadMutableTarget(target)
        } catch (e: InvalidImageException) {
            return TransferOutcome.Failure(TransferError.Unreadable(PhotoRole.TARGET))
        }
        try {
            if (!Coordinates.aspectMatches(tgtBitmap.width, tgtBitmap.height, target.width, target.height)) {
                return TransferOutcome.Failure(TransferError.Detection(PhotoRole.TARGET, AnalysisFailure.ORIENTATION_MISMATCH))
            }
            if (tgtBitmap.width != predictedW || tgtBitmap.height != predictedH) {
                // The decoder had to sample more (low memory): re-plan for the real size and re-read the Reference regions.
                tgtGeom = FaceGeometryPx.from(tgtFeatures, tgtBitmap.width, tgtBitmap.height)
                plans = planBoth(tgtGeom, refGeom, tgtBitmap.width, tgtBitmap.height, refW, refH)
                if (plans is PlanOrFailure.Failed) return reject(plans.reason)
                val again = ProcessingImageLoader.load(reference, ReferenceScale.maxLongSideFor(reference.width, reference.height, refSample)).bitmap
                try {
                    if (again.width != refW || again.height != refH) return reject(TransferFailure.WARP_FAILED)
                    for (plan in (plans as PlanOrFailure.Planned).plans) refPatches[plan.side] = copyPatch(again, plan.referenceRoi)
                } finally {
                    again.recycle()
                }
            }
            val before = scaledPreview(tgtBitmap)
            val reports = ArrayList<EyeRenderReport>(2)
            for (plan in (plans as PlanOrFailure.Planned).plans) {
                coroutineContext.ensureActive()
                val patch = copyPatch(tgtBitmap, plan.targetRoi)
                reports += EyeTransferEngine.render(plan, patch, refPatches.getValue(plan.side), params)
                tgtBitmap.setPixels(patch.pixels, 0, plan.targetRoi.width, plan.targetRoi.left, plan.targetRoi.top, plan.targetRoi.width, plan.targetRoi.height)
            }
            refPatches.clear()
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
            val face = FaceAlignment.targetToReference(tgtGeom, refGeom)
            return TransferOutcome.Success(
                TransferOutput(
                    file = file, width = tgtBitmap.width, height = tgtBitmap.height,
                    before = before, after = after, eyes = reports,
                    faceRotationDegrees = face?.let { Math.toDegrees(it.rotationRadians) } ?: 0.0,
                    faceScale = face?.scale ?: 1.0,
                    referenceSampleSize = refSample
                )
            )
        } finally {
            tgtBitmap.recycle()
        }
    }

    private sealed interface PlanOrFailure {
        class Planned(val plans: List<EyeWarpPlan>) : PlanOrFailure
        class Failed(val reason: TransferFailure) : PlanOrFailure
    }

    private fun planBoth(t: FaceGeometryPx, r: FaceGeometryPx, tw: Int, th: Int, rw: Int, rh: Int): PlanOrFailure {
        val out = ArrayList<EyeWarpPlan>(2)
        for (side in listOf(EyeSide.RIGHT, EyeSide.LEFT)) {
            when (val p = EyeTransferPlanner.plan(t.eye(side), r.eye(side), tw, th, rw, rh)) {
                is PlanResult.Success -> out += p.plan
                is PlanResult.Failure -> return PlanOrFailure.Failed(p.reason)
            }
        }
        // The two eye regions must not overlap, otherwise the second eye would read pixels already changed by the first.
        val a = out[0].targetRoi
        val b = out[1].targetRoi
        if (a.left < b.right && b.left < a.right && a.top < b.bottom && b.top < a.bottom) {
            return PlanOrFailure.Failed(TransferFailure.INCONSISTENT_LANDMARKS)
        }
        return PlanOrFailure.Planned(out)
    }

    private fun copyPatch(bitmap: Bitmap, rect: com.vyra.eyetransfer.domain.transfer.PixelRect): PixelPatch {
        val px = IntArray(rect.width * rect.height)
        bitmap.getPixels(px, 0, rect.width, rect.left, rect.top, rect.width, rect.height)
        return PixelPatch(rect, px)
    }

    /** Full Target (up to [MAX_OUTPUT_LONG_SIDE]) as a mutable bitmap; one smaller attempt on low memory. */
    private fun loadMutableTarget(target: SourceImage): Bitmap {
        var limit = MAX_OUTPUT_LONG_SIDE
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
        /** Output long side limit (decoder uses power-of-two sampling above this). */
        const val MAX_OUTPUT_LONG_SIDE = 6144
        const val PREVIEW_MAX_SIDE = 1600
        const val JPEG_QUALITY = 95
    }
}
