package com.vyra.eyetransfer.data.video

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import com.vyra.eyetransfer.core.utilities.Formatting
import com.vyra.eyetransfer.data.storage.SourceImageStorage
import com.vyra.eyetransfer.domain.models.InvalidVideoException
import com.vyra.eyetransfer.domain.models.InvalidVideoReason
import com.vyra.eyetransfer.domain.models.TargetVideo
import com.vyra.eyetransfer.domain.repositories.TargetVideoRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.coroutineContext

/**
 * Same transactional storage as the photos ([SourceImageStorage] is a generic single-slot blob
 * store), in its own directory. The picked video is copied byte-for-byte; the gallery original
 * is never modified.
 */
class LocalTargetVideoRepository(
    private val context: Context,
    private val storage: SourceImageStorage = SourceImageStorage(File(context.filesDir, "target_video")),
    private val io: CoroutineDispatcher = Dispatchers.IO
) : TargetVideoRepository {

    private val mutex = Mutex()
    private var recovered = false

    override suspend fun import(uri: Uri): Result<TargetVideo> = withContext(io) {
        try {
            val video: TargetVideo = mutex.withLock {
                ensureRecovered()
                val ctx = coroutineContext
                val displayName = queryDisplayName(uri) ?: "target_video"
                val pickedMime = context.contentResolver.getType(uri)
                val input = context.contentResolver.openInputStream(uri)
                    ?: throw InvalidVideoException(InvalidVideoReason.UNREADABLE)
                val staged = input.use { storage.stage(it) { ctx.ensureActive() } }
                try {
                    val probe = probe(staged)
                    val mime = probe.mimeType ?: pickedMime
                    val stored = storage.commit(staged, extensionFor(mime, displayName), displayName)
                    probe.toTargetVideo(stored, mime)
                } catch (t: Throwable) {
                    storage.discard(staged)
                    throw t
                }
            }
            Result.success(video)
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    override suspend fun load(): TargetVideo? = withContext(io) {
        val result: TargetVideo? = mutex.withLock {
            ensureRecovered()
            val stored = storage.current()
            if (stored == null) {
                null
            } else {
                try {
                    probe(stored.file).toTargetVideo(stored, null)
                } catch (c: CancellationException) {
                    throw c
                } catch (t: Throwable) {
                    null // unreadable file: treated as "no video"; the file itself is left alone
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
        val width: Int,
        val height: Int,
        val durationMs: Long,
        val mimeType: String?
    ) {
        fun toTargetVideo(stored: SourceImageStorage.Stored, mimeOverride: String?): TargetVideo {
            val mime = mimeOverride ?: mimeType
            return TargetVideo(
                filePath = stored.file.absolutePath,
                displayName = stored.displayName,
                width = width,
                height = height,
                durationMs = durationMs,
                sizeBytes = stored.file.length(),
                mimeType = mime,
                formatLabel = Formatting.videoFormatLabel(mime)
            )
        }
    }

    /** Checks that the file is a readable video with a picture track and reads its metadata. */
    private fun probe(file: File): Probe {
        if (file.length() == 0L) throw InvalidVideoException(InvalidVideoReason.EMPTY)
        val retriever = MediaMetadataRetriever()
        try {
            try {
                retriever.setDataSource(file.absolutePath)
            } catch (e: RuntimeException) {
                throw InvalidVideoException(InvalidVideoReason.UNREADABLE)
            }
            if (retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO) != "yes") {
                throw InvalidVideoException(InvalidVideoReason.NO_VIDEO_TRACK)
            }
            val w = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            val h = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            if (w <= 0 || h <= 0) throw InvalidVideoException(InvalidVideoReason.UNREADABLE)
            val rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            val duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val mime = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_MIMETYPE)
            val swap = rotation == 90 || rotation == 270
            return Probe(file, if (swap) h else w, if (swap) w else h, duration, mime)
        } finally {
            retriever.release()
        }
    }

    private fun extensionFor(mime: String?, displayName: String): String = when (mime?.lowercase()) {
        "video/mp4" -> "mp4"
        "video/webm" -> "webm"
        "video/quicktime" -> "mov"
        "video/x-matroska" -> "mkv"
        "video/3gpp", "video/3gpp2" -> "3gp"
        else -> displayName.substringAfterLast('.', "").takeIf { it.length in 1..5 }?.lowercase() ?: "mp4"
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
}
