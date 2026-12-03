package com.vyra.eyetransfer.data.presets

import com.vyra.eyetransfer.domain.presets.Configuration
import com.vyra.eyetransfer.domain.presets.ConfigurationStore
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * One JSON file per configuration (`cfg-<id>.json`) plus `active.id`, all inside [root]
 * (app-private storage). Every write goes to a temp file first and is then renamed atomically,
 * so a crash leaves either the old or the new file, never a half-written one.
 */
class FileConfigurationStore(private val root: File) : ConfigurationStore {
    init {
        root.mkdirs()
    }

    @Synchronized
    override fun list(): List<Configuration> {
        root.listFiles()?.filter { it.name.endsWith(TMP_SUFFIX) }?.forEach { it.delete() }
        val files = root.listFiles()?.filter { isConfigFile(it) } ?: return emptyList()
        return files.mapNotNull { file -> readFile(file) }
            .sortedWith(compareBy({ it.createdAt }, { it.id }))
    }

    @Synchronized
    override fun get(id: String): Configuration? = if (isSafeId(id)) readFile(fileFor(id)) else null

    @Synchronized
    override fun save(configuration: Configuration) {
        require(isSafeId(configuration.id)) { "Unsafe configuration id" }
        writeAtomically(fileFor(configuration.id), ConfigurationCodec.encode(configuration))
    }

    @Synchronized
    override fun delete(id: String) {
        if (isSafeId(id)) fileFor(id).delete()
    }

    @Synchronized
    override fun activeId(): String? {
        val f = File(root, ACTIVE_FILE)
        if (!f.isFile) return null
        return try {
            f.readText(Charsets.UTF_8).trim().takeIf { isSafeId(it) }
        } catch (e: IOException) {
            null
        }
    }

    @Synchronized
    override fun setActiveId(id: String?) {
        val f = File(root, ACTIVE_FILE)
        if (id == null) {
            f.delete()
        } else {
            require(isSafeId(id)) { "Unsafe configuration id" }
            writeAtomically(f, id)
        }
    }

    // ------------------------------------------------------------------

    private fun fileFor(id: String) = File(root, "$FILE_PREFIX$id$FILE_SUFFIX")

    private fun isConfigFile(f: File) = f.isFile && f.name.startsWith(FILE_PREFIX) && f.name.endsWith(FILE_SUFFIX)

    private fun isSafeId(id: String) = id.isNotEmpty() && id.length <= 64 && id.all { it.isLetterOrDigit() || it == '-' }

    /** Null for unreadable, damaged, too-new or mismatching files. They stay on disk. */
    private fun readFile(file: File): Configuration? {
        if (!file.isFile) return null
        return try {
            val c = ConfigurationCodec.decode(file.readText(Charsets.UTF_8))
            if (file.name == "$FILE_PREFIX${c.id}$FILE_SUFFIX") c else null
        } catch (e: IOException) {
            null
        } catch (e: ConfigurationFormatException) {
            null
        }
    }

    private fun writeAtomically(target: File, text: String) {
        root.mkdirs()
        val tmp = File.createTempFile("write-", TMP_SUFFIX, root)
        try {
            FileOutputStream(tmp).use { out ->
                out.write(text.toByteArray(Charsets.UTF_8))
                out.flush()
                out.fd.sync()
            }
            Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (t: Throwable) {
            tmp.delete()
            throw t
        }
    }

    private companion object {
        const val FILE_PREFIX = "cfg-"
        const val FILE_SUFFIX = ".json"
        const val TMP_SUFFIX = ".tmp"
        const val ACTIVE_FILE = "active.id"
    }
}
