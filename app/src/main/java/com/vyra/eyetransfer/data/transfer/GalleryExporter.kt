package com.vyra.eyetransfer.data.transfer

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/**
 * Copies a finished result (JPEG bytes, unchanged) into the shared gallery under Pictures/VYRA.
 * Android 10+: MediaStore, no permission. Android 8–9: public Pictures directory, which needs
 * WRITE_EXTERNAL_STORAGE (requested by the screen before calling this).
 */
class GalleryExporter(private val context: Context) {

    suspend fun export(file: File): Uri = withContext(Dispatchers.IO) {
        if (!file.isFile || file.length() <= 0L) throw IOException("Result file is missing")
        val name = file.name
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) exportMediaStore(file, name) else exportLegacy(file, name)
    }

    private fun exportMediaStore(file: File, name: String): Uri {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name)
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/" + ALBUM)
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val uri = resolver.insert(collection, values) ?: throw IOException("MediaStore insert failed")
        try {
            val out = resolver.openOutputStream(uri) ?: throw IOException("Cannot open gallery output")
            out.use { o -> file.inputStream().use { it.copyTo(o) } }
            values.clear()
            values.put(MediaStore.Images.Media.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            return uri
        } catch (t: Throwable) {
            runCatching { resolver.delete(uri, null, null) }
            throw t
        }
    }

    @Suppress("DEPRECATION")
    private fun exportLegacy(file: File, name: String): Uri {
        val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), ALBUM)
        if (!dir.isDirectory && !dir.mkdirs()) throw IOException("Cannot create the gallery folder")
        val out = File(dir, name)
        file.inputStream().use { input -> out.outputStream().use { input.copyTo(it) } }
        MediaScannerConnection.scanFile(context, arrayOf(out.absolutePath), arrayOf("image/jpeg"), null)
        return Uri.fromFile(out)
    }

    companion object {
        const val ALBUM = "VYRA"
        val needsLegacyPermission: Boolean get() = Build.VERSION.SDK_INT < Build.VERSION_CODES.Q
    }
}
