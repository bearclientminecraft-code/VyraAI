package com.vyra.eyetransfer.data.storage

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

/** Abstraction over "rename a file", so failures can be injected in tests. */
fun interface FileMover {
    @Throws(IOException::class)
    fun move(from: File, to: File)
}

object AtomicFileMover : FileMover {
    override fun move(from: File, to: File) {
        Files.move(
            from.toPath(), to.toPath(),
            StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING
        )
    }
}

/**
 * Transactional app-private storage for the single source image (pure JVM, no Android APIs).
 *
 * Layout inside [root]:
 *  - `import-*.part`        staging files (never referenced)
 *  - `blob-<uuid>.<ext>`    committed, byte-identical copies of imported images
 *  - `current.pointer`      two lines: blob file name, display name. Replaced atomically.
 *
 * Replacement protocol (the previous image is never touched before the new one is committed):
 *  1. [stage] copies the bytes to a uniquely named `.part` file.
 *  2. The caller validates the staged file.
 *  3. [commit] atomically renames it to a new blob, then atomically swaps the pointer file.
 *  4. Only after the pointer points at the new blob are older blobs deleted (best effort).
 * Any failure before step 3 completes leaves the old pointer, and therefore the old image, intact.
 *
 * Callers must serialize [stage]/[commit]/[recover]/[clear] calls that belong to one import
 * (the repository does this with a mutex). [commit], [clear], [recover] and [current] are
 * additionally synchronized. Concurrent [stage] calls are safe: every call gets its own file.
 */
class SourceImageStorage(
    private val root: File,
    private val mover: FileMover = AtomicFileMover
) {
    data class Stored(val file: File, val displayName: String)

    init {
        root.mkdirs()
    }

    private val pointerFile: File get() = File(root, POINTER_NAME)

    /** Copies [input] byte-for-byte (no re-encoding) to a unique staging file. */
    fun stage(input: InputStream, checkActive: () -> Unit = {}): File {
        root.mkdirs()
        val staged = File.createTempFile("import-", PART_SUFFIX, root)
        try {
            FileOutputStream(staged).use { out ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    checkActive()
                    val n = input.read(buffer)
                    if (n < 0) break
                    out.write(buffer, 0, n)
                }
                out.flush()
                out.fd.sync()
            }
        } catch (t: Throwable) {
            staged.delete()
            throw t
        }
        return staged
    }

    fun discard(staged: File) {
        staged.delete()
    }

    @Synchronized
    fun commit(staged: File, extension: String, displayName: String): Stored {
        val blob = File(root, "$BLOB_PREFIX${UUID.randomUUID()}.${extension.filter { it.isLetterOrDigit() }.ifEmpty { "img" }}")
        try {
            mover.move(staged, blob)
        } catch (t: Throwable) {
            staged.delete()
            blob.delete()
            throw t
        }
        val name = sanitizeName(displayName)
        try {
            writePointer(blob.name, name)
        } catch (t: Throwable) {
            blob.delete() // the previous pointer was not touched
            throw t
        }
        deleteUnreferenced(keep = blob.name)
        return Stored(blob, name)
    }

    @Synchronized
    fun current(): Stored? = readPointer()

    /**
     * Repairs the directory after a crash or an interrupted operation. Must only run while no
     * import is staging. Returns the current image, if any.
     *  - deletes staging leftovers and unreferenced blobs
     *  - if the pointer is missing/corrupt, adopts the newest blob (or a v1-layout file)
     */
    @Synchronized
    fun recover(): Stored? {
        root.mkdirs()
        root.listFiles()?.filter { it.name.endsWith(PART_SUFFIX) }?.forEach { it.delete() }
        var current = readPointer()
        if (current == null) {
            current = runCatching {
                adoptCandidate()?.also { writePointer(it.file.name, it.displayName) }
            }.getOrNull()
        }
        deleteUnreferenced(keep = current?.file?.name)
        return current
    }

    /** Removes the stored image. Blobs go first so a crash can never resurrect a removed image. */
    @Synchronized
    fun clear() {
        root.listFiles()?.forEach { f ->
            if (isBlob(f) || f.name.startsWith(LEGACY_PREFIX) || f.name == LEGACY_NAME) f.delete()
        }
        pointerFile.delete()
    }

    // ---------------------------------------------------------------- internals

    private fun isBlob(f: File) = f.name.startsWith(BLOB_PREFIX) && !f.name.endsWith(PART_SUFFIX)

    private fun writePointer(blobName: String, displayName: String) {
        val tmp = File.createTempFile("pointer-", PART_SUFFIX, root)
        try {
            FileOutputStream(tmp).use { out ->
                out.write("$blobName\n$displayName\n".toByteArray(Charsets.UTF_8))
                out.flush()
                out.fd.sync()
            }
            mover.move(tmp, pointerFile)
        } catch (t: Throwable) {
            tmp.delete()
            throw t
        }
    }

    private fun readPointer(): Stored? {
        val f = pointerFile
        if (!f.isFile) return null
        val lines = try {
            f.readLines(Charsets.UTF_8)
        } catch (e: IOException) {
            return null
        }
        val blobName = lines.firstOrNull() ?: return null
        if (!blobName.startsWith(BLOB_PREFIX) || blobName.contains('/') || blobName.contains('\\') || blobName.contains("..")) {
            return null
        }
        val blob = File(root, blobName)
        if (!blob.isFile || blob.length() == 0L) return null
        val name = lines.getOrNull(1)?.takeIf { it.isNotBlank() } ?: DEFAULT_NAME
        return Stored(blob, name)
    }

    private fun adoptCandidate(): Stored? {
        val files = root.listFiles() ?: return null
        val blob = files
            .filter { isBlob(it) && it.isFile && it.length() > 0 }
            .maxByOrNull { it.lastModified() }
        if (blob != null) return Stored(blob, DEFAULT_NAME)
        // Layout of milestone 1: source_original.<ext> + source_name.txt
        val legacy = files.firstOrNull { it.isFile && it.name.startsWith(LEGACY_PREFIX) && it.length() > 0 } ?: return null
        val ext = legacy.extension.ifEmpty { "img" }
        val target = File(root, "$BLOB_PREFIX${UUID.randomUUID()}.$ext")
        mover.move(legacy, target)
        val legacyName = File(root, LEGACY_NAME).takeIf { it.isFile }?.let { runCatching { it.readText() }.getOrNull() }
        return Stored(target, sanitizeName(legacyName ?: legacy.name))
    }

    private fun deleteUnreferenced(keep: String?) {
        root.listFiles()?.forEach { f ->
            val orphan = (isBlob(f) && f.name != keep) || f.name.startsWith(LEGACY_PREFIX) || f.name == LEGACY_NAME
            if (orphan) f.delete()
        }
    }

    private fun sanitizeName(raw: String): String =
        raw.replace(Regex("\\p{Cntrl}"), " ").trim().take(255).ifEmpty { DEFAULT_NAME }

    companion object {
        const val BLOB_PREFIX = "blob-"
        const val POINTER_NAME = "current.pointer"
        const val PART_SUFFIX = ".part"
        private const val LEGACY_PREFIX = "source_original."
        private const val LEGACY_NAME = "source_name.txt"
        private const val DEFAULT_NAME = "source_image"
    }
}
