package com.vyra.eyetransfer.data.masks

import com.vyra.eyetransfer.domain.models.SourceImage
import java.io.File

/**
 * Identity of a stored photo: SHA-256 of its bytes plus the size/EXIF facts the coordinates depend on.
 * Reads the file (read-only); call it off the main thread.
 */
fun SourceImage.toFingerprint(): SourceFingerprint {
    val file = File(filePath)
    return SourceFingerprint(
        sha256 = MaskStore.sha256(file),
        sizeBytes = file.length(),
        displayName = displayName,
        storedWidth = storedWidth,
        storedHeight = storedHeight,
        exifOrientation = exifOrientation,
        orientedWidth = width,
        orientedHeight = height
    )
}
