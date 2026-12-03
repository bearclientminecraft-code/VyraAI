package com.vyra.eyetransfer.data.masks

import com.vyra.eyetransfer.core.masks.MaskRasterizer
import com.vyra.eyetransfer.core.masks.PngEncoder
import com.vyra.eyetransfer.domain.masks.AlphaLayer
import com.vyra.eyetransfer.domain.masks.EyeLayer
import com.vyra.eyetransfer.domain.masks.MaskSet
import com.vyra.eyetransfer.domain.masks.RegionId
import com.vyra.eyetransfer.domain.masks.RegionKind
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

sealed interface MaskLoadResult {
    /** Nothing saved yet. */
    data object None : MaskLoadResult
    /** Masks exist but belong to another photo (or to another interpretation of it). They are kept on disk. */
    data object SourceChanged : MaskLoadResult
    /** Unreadable, inconsistent or written by a newer app version. The files are left untouched. */
    data class Unusable(val newerVersion: Boolean) : MaskLoadResult
    data class Loaded(val document: MaskDocument) : MaskLoadResult
}

/**
 * Saves prepared masks next to the app's private data:
 * ```
 * <root>/masks.json          manifest (see MaskManifest)
 * <root>/png/<region>__<layer>.png   8-bit grayscale mask, cropped to its content
 * ```
 * A save is transactional: everything is written into `<root>.new`, then the directories are swapped
 * (`<root>` -> `<root>.old`, `<root>.new` -> `<root>`), so a crash leaves the old or the new set,
 * never a mix; [recover] repairs an interrupted swap. The source photo is only READ (hashing).
 */
class MaskStore(private val root: File) {

    private val staging = File(root.parentFile, root.name + ".new")
    private val backup = File(root.parentFile, root.name + ".old")

    /** Re-rasterizes every layer of [current], writes PNGs and the manifest, then swaps them in. */
    @Synchronized
    fun save(
        source: SourceFingerprint,
        current: MaskSet,
        detected: MaskSet,
        now: Long = System.currentTimeMillis(),
        beforeEachFile: () -> Unit = {}
    ): MaskDocument {
        require(current.imageWidth == source.orientedWidth && current.imageHeight == source.orientedHeight) {
            "mask size does not match the oriented source size"
        }
        recover()
        staging.deleteRecursively()
        val pngDir = File(staging, PNG_DIR)
        if (!pngDir.mkdirs()) throw IOException("Cannot create ${pngDir.path}")
        try {
            val layers = ArrayList<SavedLayer>()
            fun write(regionKey: String, layerKey: String, layer: AlphaLayer?) {
                if (layer == null) {
                    layers += SavedLayer(regionKey, layerKey, null, null)
                    return
                }
                beforeEachFile()
                val name = "${regionKey}__$layerKey.png"
                writeFile(File(pngDir, name), PngEncoder.encodeGray8(layer.rect.width, layer.rect.height, layer.data))
                layers += SavedLayer(regionKey, layerKey, "$PNG_DIR/$name", layer.rect)
            }
            for (id in RegionId.entries) {
                if (id.kind == RegionKind.EYE) {
                    val eye = current.eye(id)
                    val rendered = MaskRasterizer.eyeLayers(eye, current.imageWidth, current.imageHeight)
                    for (l in EyeLayer.entries) write(id.key, l.key, rendered[l])
                } else {
                    val m = current.shapeMask(id)
                    write(id.key, id.key, MaskRasterizer.shapeLayer(m.shape, current.imageWidth, current.imageHeight))
                }
            }
            val created = readCreatedAt() ?: now
            val doc = MaskDocument(source, current, detected, layers, created, now)
            writeFile(File(staging, MANIFEST), MaskManifest.encode(doc).toByteArray(Charsets.UTF_8))

            if (root.exists()) {
                backup.deleteRecursively()
                Files.move(root.toPath(), backup.toPath(), StandardCopyOption.ATOMIC_MOVE)
            }
            try {
                Files.move(staging.toPath(), root.toPath(), StandardCopyOption.ATOMIC_MOVE)
            } catch (t: Throwable) {
                if (backup.exists() && !root.exists()) Files.move(backup.toPath(), root.toPath(), StandardCopyOption.ATOMIC_MOVE)
                throw t
            }
            backup.deleteRecursively()
            return doc
        } catch (t: Throwable) {
            staging.deleteRecursively()
            throw t
        }
    }

    @Synchronized
    fun load(expected: SourceFingerprint): MaskLoadResult {
        recover()
        val manifest = File(root, MANIFEST)
        if (!manifest.isFile) return MaskLoadResult.None
        val doc = try {
            MaskManifest.decode(manifest.readText(Charsets.UTF_8))
        } catch (e: MaskFormatException) {
            return MaskLoadResult.Unusable(newerVersion = e.unsupportedVersion)
        } catch (e: IOException) {
            return MaskLoadResult.Unusable(newerVersion = false)
        }
        if (!doc.source.sameSourceAs(expected)) return MaskLoadResult.SourceChanged
        if (!isConsistent(doc)) return MaskLoadResult.Unusable(newerVersion = false)
        return MaskLoadResult.Loaded(doc)
    }

    /**
     * A manifest is only usable if everything in it agrees with the photo it claims to belong to:
     * both mask sets have exactly the oriented photo's size, every expected layer is listed once,
     * every layer rectangle lies inside the photo, and every PNG exists, lives under png/ and has
     * exactly the size its rectangle says. Otherwise coordinates could silently land on the wrong pixels.
     */
    private fun isConsistent(doc: MaskDocument): Boolean {
        val w = doc.source.orientedWidth
        val h = doc.source.orientedHeight
        if (doc.current.imageWidth != w || doc.current.imageHeight != h) return false
        if (doc.detected.imageWidth != w || doc.detected.imageHeight != h) return false

        val expected = HashSet<Pair<String, String>>()
        for (id in RegionId.entries) {
            if (id.kind == RegionKind.EYE) EyeLayer.entries.forEach { expected += id.key to it.key }
            else expected += id.key to id.key
        }
        val listed = doc.layers.map { it.regionKey to it.layerKey }
        if (listed.size != expected.size || listed.toSet() != expected) return false

        for (l in doc.layers) {
            val name = l.file ?: continue
            val rect = l.rect ?: return false
            if (rect.left < 0 || rect.top < 0 || rect.right > w || rect.bottom > h) return false
            if (!name.startsWith("$PNG_DIR/") || name.contains("..") || name.contains('\\')) return false
            val file = File(root, name)
            if (!file.isFile || file.length() <= 0L) return false
            val size = readPngSize(file) ?: return false
            if (size.first != rect.width || size.second != rect.height) return false
        }
        return true
    }

    /** Width and height from the IHDR chunk of an 8-bit grayscale PNG; null if the file is not one. */
    private fun readPngSize(file: File): Pair<Int, Int>? {
        val head = ByteArray(26)
        try {
            file.inputStream().use { input ->
                var read = 0
                while (read < head.size) {
                    val n = input.read(head, read, head.size - read)
                    if (n < 0) return null
                    read += n
                }
            }
        } catch (e: IOException) {
            return null
        }
        val signature = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        for (i in signature.indices) if (head[i] != signature[i]) return null
        if (String(head, 12, 4, Charsets.US_ASCII) != "IHDR") return null
        fun int32(o: Int): Int =
            ((head[o].toInt() and 0xFF) shl 24) or ((head[o + 1].toInt() and 0xFF) shl 16) or
                ((head[o + 2].toInt() and 0xFF) shl 8) or (head[o + 3].toInt() and 0xFF)
        if (head[24].toInt() != 8 || head[25].toInt() != 0) return null // 8-bit grayscale only
        return int32(16) to int32(20)
    }

    /** Removes the saved masks (not the photo). */
    @Synchronized
    fun clear() {
        recover()
        root.deleteRecursively()
        staging.deleteRecursively()
        backup.deleteRecursively()
    }

    /** Finishes or undoes an interrupted swap. Safe to call at any time. */
    @Synchronized
    fun recover() {
        if (!root.exists() && backup.exists()) {
            Files.move(backup.toPath(), root.toPath(), StandardCopyOption.ATOMIC_MOVE)
        }
        if (root.exists()) backup.deleteRecursively()
        staging.deleteRecursively()
    }

    private fun readCreatedAt(): Long? = try {
        File(root, MANIFEST).takeIf { it.isFile }?.let { MaskManifest.decode(it.readText(Charsets.UTF_8)).createdAt }
    } catch (e: Exception) {
        null
    }

    private fun writeFile(f: File, bytes: ByteArray) {
        FileOutputStream(f).use { out ->
            out.write(bytes)
            out.flush()
            out.fd.sync()
        }
    }

    companion object {
        const val MANIFEST = "masks.json"
        const val PNG_DIR = "png"

        /** SHA-256 of the file's bytes, streamed; the file is opened read-only. */
        fun sha256(file: File): String {
            val md = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    md.update(buf, 0, n)
                }
            }
            return md.digest().joinToString("") { "%02x".format(it) }
        }
    }
}
