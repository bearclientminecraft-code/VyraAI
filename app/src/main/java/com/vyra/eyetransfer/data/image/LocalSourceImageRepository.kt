package com.vyra.eyetransfer.data.image

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import androidx.exifinterface.media.ExifInterface
import com.vyra.eyetransfer.core.imageprocessing.DetectedFormat
import com.vyra.eyetransfer.core.imageprocessing.ExifOrientation
import com.vyra.eyetransfer.core.imageprocessing.ImageFormats
import com.vyra.eyetransfer.core.imageprocessing.ImageIntegrity
import com.vyra.eyetransfer.core.imageprocessing.SampleSize
import com.vyra.eyetransfer.data.storage.SourceImageStorage
import com.vyra.eyetransfer.domain.models.InvalidImageException
import com.vyra.eyetransfer.domain.models.InvalidReason
import com.vyra.eyetransfer.domain.models.SourceImage
import com.vyra.eyetransfer.domain.repositories.SourceImageRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.coroutineContext

class LocalSourceImageRepository(
    private val context: Context,
    private val storage: SourceImageStorage = SourceImageStorage(File(context.filesDir, "source")),
    private val io: CoroutineDispatcher = Dispatchers.IO
) : SourceImageRepository {

    /** Serializes import / load / remove so they never interleave. */
    private val mutex = Mutex()
    private var recovered = false

    override suspend fun import(uri: Uri): Result<SourceImage> = withContext(io) {
        try {
            val image: SourceImage = mutex.withLock {
                ensureRecovered()
                val ctx = coroutineContext
                val displayName = queryDisplayName(uri) ?: "source_image"
                val input = context.contentResolver.openInputStream(uri)
                    ?: throw InvalidImageException(InvalidReason.UNREADABLE, "The selected image could not be opened.")
                val staged = input.use { storage.stage(it) { ctx.ensureActive() } }
                try {
                    val probe = validate(staged)
                    val stored = storage.commit(staged, ImageFormats.extensionFor(probe.format.mimeType), displayName)
                    probe.toSourceImage(stored)
                } catch (t: Throwable) {
                    storage.discard(staged)
                    throw t
                }
            }
            Result.success(image)
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    override suspend fun load(): SourceImage? = withContext(io) {
        val result: SourceImage? = mutex.withLock {
            ensureRecovered()
            val stored = storage.current()
            if (stored == null) {
                null
            } else {
                try {
                    validate(stored.file).toSourceImage(stored)
                } catch (c: CancellationException) {
                    throw c
                } catch (t: Throwable) {
                    null // unreadable file: treated as "no image"; the file itself is left alone
                }
            }
        }
        result
    }

    override suspend fun remove() = withContext(io) {
        mutex.withLock {
            ensureRecovered()
            storage.clear()
        }
    }

    // ------------------------------------------------------------------

    private fun ensureRecovered() {
        if (!recovered) {
            runCatching { storage.recover() }
            recovered = true
        }
    }

    private class Probe(
        val file: File,
        val format: DetectedFormat,
        val storedWidth: Int,
        val storedHeight: Int,
        val orientation: Int
    ) {
        fun toSourceImage(stored: SourceImageStorage.Stored): SourceImage {
            val (w, h) = ExifOrientation.orientedSize(storedWidth, storedHeight, orientation)
            return SourceImage(
                filePath = stored.file.absolutePath,
                displayName = stored.displayName,
                width = w,
                height = h,
                storedWidth = storedWidth,
                storedHeight = storedHeight,
                exifOrientation = orientation,
                sizeBytes = stored.file.length(),
                mimeType = format.mimeType,
                formatLabel = format.label
            )
        }
    }

    /**
     * Full validation without decoding the full-resolution image:
     * structure check, bounds, dimension limits, and a down-sampled test decode.
     */
    private fun validate(file: File): Probe {
        val format = ImageIntegrity.verify(file)

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            throw if (format == DetectedFormat.HEIF) {
                InvalidImageException(
                    InvalidReason.UNSUPPORTED_FORMAT,
                    "This device cannot read HEIC images. Choose a JPEG or PNG image."
                )
            } else {
                InvalidImageException(InvalidReason.CORRUPTED, "The image file is damaged and cannot be read.")
            }
        }
        ImageIntegrity.validateDimensions(bounds.outWidth, bounds.outHeight)
        probeDecode(file, bounds.outWidth, bounds.outHeight)

        val orientation = try {
            ExifOrientation.normalize(
                ExifInterface(file.absolutePath)
                    .getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
            )
        } catch (e: Exception) {
            ExifOrientation.NORMAL
        }
        return Probe(file, format, bounds.outWidth, bounds.outHeight, orientation)
    }

    private fun probeDecode(file: File, width: Int, height: Int) {
        val opts = BitmapFactory.Options().apply {
            inSampleSize = SampleSize.calculate(width, height, PROBE_MAX_SIDE)
            inPreferredConfig = Bitmap.Config.RGB_565 // validation only, never shown or processed
        }
        val bitmap: Bitmap? = try {
            BitmapFactory.decodeFile(file.absolutePath, opts)
        } catch (oom: OutOfMemoryError) {
            throw InvalidImageException(InvalidReason.UNREADABLE, "Not enough memory to check this image. Close other apps and try again.")
        }
        if (bitmap == null) {
            throw InvalidImageException(InvalidReason.CORRUPTED, "The image data could not be decoded. The file may be damaged.")
        }
        bitmap.recycle()
    }

    private fun queryDisplayName(uri: Uri): String? = try {
        if (uri.scheme == "file") {
            uri.lastPathSegment
        } else {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
        }
    } catch (e: Exception) {
        null
    }

    private companion object {
        const val PROBE_MAX_SIDE = 1024
    }
}
