package com.vyra.eyetransfer.data.transfer

import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * App-private storage for processed results (pure JVM). It lives in its own directory, separate from
 * the Reference and Target slots, so a result can never overwrite or replace an original photo.
 * Only the newest [KEEP] results are kept.
 */
class TransferResultStore(private val root: File) {
    init {
        root.mkdirs()
    }

    /** Writes a result through [write] to a staging file and atomically renames it into place. */
    @Throws(IOException::class)
    fun save(write: (OutputStream) -> Unit): File {
        root.mkdirs()
        val part = File.createTempFile("result-", PART_SUFFIX, root)
        try {
            part.outputStream().buffered().use { write(it) }
            if (part.length() <= 0L) throw IOException("Empty result file")
            val target = File(root, "$PREFIX${System.currentTimeMillis()}$EXTENSION")
            Files.move(part.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            prune()
            return target
        } finally {
            if (part.exists()) part.delete()
        }
    }

    /** Committed results, newest first. */
    fun results(): List<File> =
        root.listFiles { f -> f.isFile && f.name.startsWith(PREFIX) && f.name.endsWith(EXTENSION) }
            ?.sortedByDescending { it.name }
            .orEmpty()

    private fun prune() {
        results().drop(KEEP).forEach { it.delete() }
        root.listFiles { f -> f.name.endsWith(PART_SUFFIX) }?.forEach { it.delete() }
    }

    companion object {
        const val DIRECTORY = "transfer_results"
        const val PREFIX = "vyra-eye-transfer-"
        const val EXTENSION = ".jpg"
        private const val PART_SUFFIX = ".part"
        const val KEEP = 3
    }
}
