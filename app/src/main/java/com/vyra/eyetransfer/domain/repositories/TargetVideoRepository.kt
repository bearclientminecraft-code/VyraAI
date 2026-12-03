package com.vyra.eyetransfer.domain.repositories

import android.net.Uri
import com.vyra.eyetransfer.domain.models.TargetVideo

/**
 * Owns the single app-private target video. Operations are serialized; a failed or cancelled
 * [import] leaves the previous video untouched.
 */
interface TargetVideoRepository {
    suspend fun import(uri: Uri): Result<TargetVideo>

    /** Returns the stored, still readable target video, or null if there is none. */
    suspend fun load(): TargetVideo?

    suspend fun remove()
}
