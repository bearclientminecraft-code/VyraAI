package com.vyra.eyetransfer.data.analysis

import android.content.Context
import android.graphics.Bitmap
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.facelandmarker.FaceLandmarker
import com.vyra.eyetransfer.core.geometry.Coordinates
import com.vyra.eyetransfer.core.imageprocessing.ImageMemoryException
import com.vyra.eyetransfer.core.imageprocessing.ProcessingImageLoader
import com.vyra.eyetransfer.domain.analysis.AnalysisFailure
import com.vyra.eyetransfer.domain.analysis.AnalysisResult
import com.vyra.eyetransfer.domain.analysis.FaceFeatureExtractor
import com.vyra.eyetransfer.domain.analysis.PointF2
import com.vyra.eyetransfer.domain.analysis.SourceImageAnalyzer
import com.vyra.eyetransfer.domain.models.InvalidImageException
import com.vyra.eyetransfer.domain.models.SourceImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Real detection with the MediaPipe Face Landmarker (478 landmarks including the iris).
 *
 * Pixels come from [ProcessingImageLoader], which applies EXIF orientation, so the model sees the
 * photo the way the user sees it and returns coordinates normalized to that oriented bitmap.
 * Those are kept as they are (normalized coordinates do not depend on the bitmap size).
 * The landmarker is created for one analysis and closed afterwards, so no native memory is held
 * between analyses.
 */
class MediaPipeFaceAnalyzer(
    private val context: Context,
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default
) : SourceImageAnalyzer {

    /** One analysis at a time: the model needs a lot of memory and the CPU. */
    private val mutex = Mutex()

    override suspend fun analyze(image: SourceImage): AnalysisResult = withContext(dispatcher) {
        mutex.withLock {
            try {
                analyzeLocked(image)
            } catch (c: CancellationException) {
                throw c
            } catch (t: OutOfMemoryError) {
                AnalysisResult.Failure(AnalysisFailure.OUT_OF_MEMORY)
            } catch (t: Throwable) {
                AnalysisResult.Failure(AnalysisFailure.DETECTION_FAILED)
            }
        }
    }

    private fun analyzeLocked(image: SourceImage): AnalysisResult {
        val bitmap: Bitmap = try {
            ProcessingImageLoader.load(image, ANALYSIS_MAX_SIDE).bitmap
        } catch (e: ImageMemoryException) {
            return AnalysisResult.Failure(AnalysisFailure.OUT_OF_MEMORY)
        } catch (e: InvalidImageException) {
            return AnalysisResult.Failure(AnalysisFailure.IMAGE_UNREADABLE)
        }
        try {
            if (!Coordinates.aspectMatches(bitmap.width, bitmap.height, image.width, image.height)) {
                return AnalysisResult.Failure(AnalysisFailure.ORIENTATION_MISMATCH)
            }
            val landmarker = createLandmarker()
                ?: return AnalysisResult.Failure(AnalysisFailure.MODEL_UNAVAILABLE)
            try {
                val result = landmarker.detect(BitmapImageBuilder(bitmap).build())
                val faces = result.faceLandmarks().map { face -> face.map { PointF2(it.x(), it.y()) } }
                val depths = result.faceLandmarks().map { face -> face.map { it.z() } }
                return FaceFeatureExtractor.extract(faces, image.width, image.height, depths)
            } finally {
                landmarker.close()
            }
        } finally {
            if (!bitmap.isRecycled) bitmap.recycle()
        }
    }

    /** Null when the model file is missing or cannot be loaded. */
    private fun createLandmarker(): FaceLandmarker? = try {
        val base = BaseOptions.builder().setModelAssetPath(MODEL_ASSET).build()
        val options = FaceLandmarker.FaceLandmarkerOptions.builder()
            .setBaseOptions(base)
            .setRunningMode(RunningMode.IMAGE)
            .setNumFaces(MAX_FACES)
            .setMinFaceDetectionConfidence(MIN_CONFIDENCE)
            .setMinFacePresenceConfidence(MIN_CONFIDENCE)
            .setOutputFaceBlendshapes(false)
            .build()
        FaceLandmarker.createFromOptions(context.applicationContext, options)
    } catch (e: RuntimeException) {
        null
    }

    private companion object {
        const val MODEL_ASSET = "face_landmarker.task"
        /** Long side of the bitmap given to the model. The detector works on small crops anyway. */
        const val ANALYSIS_MAX_SIDE = 1536
        const val MAX_FACES = 5
        const val MIN_CONFIDENCE = 0.5f
    }
}
