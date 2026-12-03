package com.vyra.eyetransfer.core.imageprocessing

import com.vyra.eyetransfer.domain.models.InvalidImageException
import com.vyra.eyetransfer.domain.models.InvalidReason
import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile
import java.util.zip.CRC32

enum class DetectedFormat(val label: String, val mimeType: String) {
    JPEG("JPEG", "image/jpeg"),
    PNG("PNG", "image/png"),
    WEBP("WebP", "image/webp"),
    HEIF("HEIC/HEIF", "image/heif")
}

/**
 * Cheap, decode-free structural validation of an image file (pure JVM, no Android APIs).
 * It reads the file sequentially, never allocates pixel memory and never modifies the file.
 *
 *  - JPEG: walks the marker segments through every scan up to the End-Of-Image marker.
 *  - PNG: walks all chunks and verifies every CRC-32 up to IEND.
 *  - WebP: checks the RIFF size against the file length.
 *  - HEIF: checks that the ISO-BMFF box sizes add up to the file length.
 *
 * Limits: damaged pixel data inside an otherwise well-formed JPEG/WebP/HEIF stream cannot be
 * detected without decoding; the repository additionally performs a down-sampled decode.
 */
object ImageIntegrity {
    const val MIN_SIDE = 32
    const val MAX_SIDE = 30_000
    const val MAX_PIXELS = 300_000_000L

    private const val SUPPORTED_HINT = "Choose a JPEG, PNG, WebP or HEIC image."
    private val HEIF_BRANDS = setOf("heic", "heix", "hevc", "hevx", "heim", "heis", "mif1", "msf1")
    private val PNG_SIGNATURE = byteArrayOf(
        0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A
    )
    private val IHDR = byteArrayOf(0x49, 0x48, 0x44, 0x52)

    fun sniff(h: ByteArray, n: Int = h.size): DetectedFormat? {
        if (n >= 3 && h.u(0) == 0xFF && h.u(1) == 0xD8 && h.u(2) == 0xFF) return DetectedFormat.JPEG
        if (n >= 8 && PNG_SIGNATURE.indices.all { h[it] == PNG_SIGNATURE[it] }) return DetectedFormat.PNG
        if (n >= 12 && h.ascii(0, 4) == "RIFF" && h.ascii(8, 4) == "WEBP") return DetectedFormat.WEBP
        if (n >= 12 && h.ascii(4, 4) == "ftyp" && h.ascii(8, 4) in HEIF_BRANDS) return DetectedFormat.HEIF
        return null
    }

    /** Throws [InvalidImageException] when the file is empty, unsupported, truncated or damaged. */
    fun verify(file: File): DetectedFormat {
        val total = file.length()
        if (total == 0L) throw InvalidImageException(InvalidReason.EMPTY, "The selected file is empty.")
        val header = ByteArray(16)
        var n = 0
        file.inputStream().use { n = it.read(header, 0, header.size).coerceAtLeast(0) }
        val format = sniff(header, n) ?: throw unsupported(header, n)
        when (format) {
            DetectedFormat.JPEG -> checkJpeg(file)
            DetectedFormat.PNG -> checkPng(file)
            DetectedFormat.WEBP -> checkWebp(header, n, total)
            DetectedFormat.HEIF -> checkHeif(file, total)
        }
        return format
    }

    fun validateDimensions(width: Int, height: Int) {
        if (width < MIN_SIDE || height < MIN_SIDE) {
            throw InvalidImageException(
                InvalidReason.DIMENSIONS,
                "The image is too small ($width × $height px). Use an image of at least $MIN_SIDE × $MIN_SIDE px."
            )
        }
        if (width > MAX_SIDE || height > MAX_SIDE || width.toLong() * height > MAX_PIXELS) {
            throw InvalidImageException(
                InvalidReason.DIMENSIONS,
                "The image is too large ($width × $height px). The limit is $MAX_SIDE px per side and ${MAX_PIXELS / 1_000_000} megapixels."
            )
        }
    }

    // ---------------------------------------------------------------- JPEG

    private fun checkJpeg(file: File) {
        file.inputStream().use { stream ->
            val s = ByteSource(stream)
            if (s.read() != 0xFF || s.read() != 0xD8) throw corrupted("invalid JPEG header")
            var sawScan = false
            var pending = -1
            while (true) {
                var marker: Int
                if (pending >= 0) {
                    marker = pending
                    pending = -1
                } else {
                    var c = s.read()
                    while (c != -1 && c != 0xFF) c = s.read()
                    if (c == -1) throw truncated()
                    var m = s.read()
                    while (m == 0xFF) m = s.read()
                    if (m == -1) throw truncated()
                    if (m == 0) continue
                    marker = m
                }
                if (marker == 0xD9) {
                    if (sawScan) return
                    throw corrupted("no image data")
                }
                if (marker == 0xD8 || marker == 0x01 || marker in 0xD0..0xD7) continue
                val hi = s.read()
                val lo = s.read()
                if (lo == -1) throw truncated()
                val length = hi * 256 + lo
                if (length < 2) throw corrupted("invalid segment length")
                if (!s.skip((length - 2).toLong())) throw truncated()
                if (marker == 0xDA) {
                    sawScan = true
                    while (true) {
                        val c = s.read()
                        if (c == -1) throw truncated()
                        if (c != 0xFF) continue
                        var next = s.read()
                        while (next == 0xFF) next = s.read()
                        if (next == -1) throw truncated()
                        if (next == 0 || next in 0xD0..0xD7) continue
                        pending = next
                        break
                    }
                }
            }
        }
    }

    // ----------------------------------------------------------------- PNG

    private fun checkPng(file: File) {
        try {
            DataInputStream(file.inputStream().buffered()).use { din ->
                din.skipBytes(8)
                val type = ByteArray(4)
                val chunk = ByteArray(64 * 1024)
                val crc = CRC32()
                var first = true
                var sawIdat = false
                while (true) {
                    val length = din.readInt().toLong() and 0xFFFFFFFFL
                    din.readFully(type)
                    if (first) {
                        if (!type.contentEquals(IHDR) || length != 13L) throw corrupted("missing PNG header chunk")
                        first = false
                    }
                    crc.reset()
                    crc.update(type)
                    var left = length
                    while (left > 0) {
                        val r = din.read(chunk, 0, minOf(left, chunk.size.toLong()).toInt())
                        if (r < 0) throw truncated()
                        crc.update(chunk, 0, r)
                        left -= r
                    }
                    val stored = din.readInt().toLong() and 0xFFFFFFFFL
                    if (stored != crc.value) throw corrupted("PNG checksum mismatch")
                    val name = String(type, Charsets.ISO_8859_1)
                    if (name == "IDAT") sawIdat = true
                    if (name == "IEND") {
                        if (!sawIdat) throw corrupted("no image data")
                        return
                    }
                }
            }
        } catch (e: EOFException) {
            throw truncated()
        }
    }

    // ---------------------------------------------------------------- WebP

    private fun checkWebp(h: ByteArray, n: Int, total: Long) {
        if (n < 12) throw truncated()
        val riffSize = (h.u(4) or (h.u(5) shl 8) or (h.u(6) shl 16) or (h.u(7) shl 24)).toLong() and 0xFFFFFFFFL
        if (riffSize < 4) throw corrupted("invalid WebP size")
        if (total < riffSize + 8) throw truncated()
    }

    // ---------------------------------------------------------------- HEIF

    private fun checkHeif(file: File, total: Long) {
        RandomAccessFile(file, "r").use { raf ->
            var pos = 0L
            while (total - pos >= 8) {
                raf.seek(pos)
                val size32 = raf.readInt().toLong() and 0xFFFFFFFFL
                raf.skipBytes(4)
                val size: Long = when (size32) {
                    0L -> total - pos
                    1L -> {
                        if (total - pos < 16) throw truncated()
                        raf.readLong()
                    }
                    else -> size32
                }
                if (size < 8) throw corrupted("invalid box size")
                if (pos + size > total) throw truncated()
                pos += size
            }
        }
    }

    // ------------------------------------------------------------- helpers

    private fun unsupported(h: ByteArray, n: Int): InvalidImageException {
        val kind = when {
            n >= 3 && h.ascii(0, 3) == "GIF" -> "GIF"
            n >= 2 && h.u(0) == 'B'.code && h.u(1) == 'M'.code -> "BMP"
            n >= 12 && h.ascii(4, 4) == "ftyp" -> "This HEIF/AVIF variant"
            else -> null
        }
        val msg = if (kind != null) {
            "$kind is not supported. $SUPPORTED_HINT"
        } else {
            "This file is not a supported image. $SUPPORTED_HINT"
        }
        return InvalidImageException(InvalidReason.UNSUPPORTED_FORMAT, msg)
    }

    private fun truncated() = InvalidImageException(
        InvalidReason.TRUNCATED,
        "The image file is incomplete (it ends unexpectedly). Re-download or re-export it and try again."
    )

    private fun corrupted(detail: String) = InvalidImageException(
        InvalidReason.CORRUPTED,
        "The image file is damaged ($detail)."
    )

    private fun ByteArray.u(i: Int): Int = this[i].toInt() and 0xFF
    private fun ByteArray.ascii(from: Int, len: Int): String = String(this, from, len, Charsets.ISO_8859_1)

    /** Minimal buffered byte reader: read() returns -1 at EOF. */
    private class ByteSource(private val input: InputStream) {
        private val buf = ByteArray(64 * 1024)
        private var pos = 0
        private var lim = 0

        fun read(): Int {
            if (pos == lim) {
                lim = input.read(buf, 0, buf.size)
                pos = 0
                if (lim <= 0) {
                    lim = 0
                    return -1
                }
            }
            return buf[pos++].toInt() and 0xFF
        }

        fun skip(count: Long): Boolean {
            var left = count
            while (left > 0) {
                if (pos == lim) {
                    lim = input.read(buf, 0, buf.size)
                    pos = 0
                    if (lim <= 0) {
                        lim = 0
                        return false
                    }
                }
                val step = minOf(left, (lim - pos).toLong()).toInt()
                pos += step
                left -= step
            }
            return true
        }
    }
}
