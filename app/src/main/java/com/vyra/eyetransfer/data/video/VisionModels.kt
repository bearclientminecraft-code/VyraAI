package com.vyra.eyetransfer.data.video

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import kotlin.coroutines.coroutineContext

/**
 * The two occlusion models (Apache-2.0, published by Google for MediaPipe) are ~24 MB together, so
 * they are not packed into the APK but downloaded once into app storage when occlusion detection is
 * first used. Without them, occlusion detection is reported as unavailable (never faked).
 */
class VisionModels(context: Context) {
    enum class Model(val fileName: String, val url: String, val minBytes: Long) {
        SEGMENTER(
            "selfie_multiclass_256x256.tflite",
            "https://storage.googleapis.com/mediapipe-models/image_segmenter/selfie_multiclass_256x256/float32/latest/selfie_multiclass_256x256.tflite",
            1_000_000L
        ),
        HANDS(
            "hand_landmarker.task",
            "https://storage.googleapis.com/mediapipe-models/hand_landmarker/hand_landmarker/float16/latest/hand_landmarker.task",
            1_000_000L
        )
    }

    private val dir = File(context.filesDir, "models")

    fun file(m: Model) = File(dir, m.fileName)
    fun isAvailable(m: Model) = file(m).let { it.isFile && it.length() >= m.minBytes }
    val allAvailable: Boolean get() = Model.values().all(::isAvailable)

    /** Downloads missing models; [onProgress] gets downloaded / total bytes of all missing files. */
    suspend fun ensure(onProgress: (Long, Long) -> Unit): Boolean = withContext(Dispatchers.IO) {
        dir.mkdirs()
        for (m in Model.values()) {
            if (isAvailable(m)) continue
            val part = File(dir, m.fileName + ".part")
            try {
                val c = URL(m.url).openConnection() as HttpURLConnection
                c.connectTimeout = 20_000; c.readTimeout = 60_000
                try {
                    if (c.responseCode !in 200..299) return@withContext false
                    val total = c.contentLengthLong
                    var done = 0L
                    c.inputStream.use { input -> part.outputStream().use { out ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            coroutineContext.ensureActive()
                            val n = input.read(buf); if (n < 0) break
                            out.write(buf, 0, n); done += n; onProgress(done, total)
                        }
                    } }
                } finally { c.disconnect() }
                if (part.length() < m.minBytes || !part.renameTo(file(m))) { part.delete(); return@withContext false }
            } catch (e: java.io.IOException) {
                part.delete(); return@withContext false
            }
        }
        true
    }

    /** Memory-mapped model for BaseOptions.setModelAssetBuffer (direct buffer, no copy). */
    fun map(m: Model): ByteBuffer = FileInputStream(file(m)).use { it.channel.map(FileChannel.MapMode.READ_ONLY, 0, it.channel.size()) }
}
