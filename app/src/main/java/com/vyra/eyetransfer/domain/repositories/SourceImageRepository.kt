package com.vyra.eyetransfer.domain.repositories

import android.net.Uri
import com.vyra.eyetransfer.domain.models.SourceImage

/**
 * Owns the single app-private source image. All operations are serialized: they never
 * interleave, and a failed or cancelled [import] leaves the previous image untouched.
 */
interface SourceImageRepository {
    suspend fun import(uri: Uri): Result<SourceImage>

    /** Returns the stored, still valid source image, or null if there is none. */
    suspend fun load(): SourceImage?

    suspend fun remove()
}
