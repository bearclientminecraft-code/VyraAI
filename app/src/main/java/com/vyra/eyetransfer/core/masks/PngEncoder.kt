package com.vyra.eyetransfer.core.masks

import java.io.ByteArrayOutputStream
import java.util.zip.CRC32
import java.util.zip.Deflater

/** Minimal PNG writer for 8-bit grayscale masks (pure JVM, no Android types). */
object PngEncoder {
    private val SIGNATURE = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)

    fun encodeGray8(width: Int, height: Int, data: ByteArray): ByteArray {
        require(width > 0 && height > 0) { "size must be positive" }
        require(data.size.toLong() == width.toLong() * height) { "data size does not match the image size" }
        val rowBytes = width.toLong() + 1
        require(rowBytes * height <= Int.MAX_VALUE.toLong()) { "image too large" }

        val raw = ByteArray((rowBytes * height).toInt())
        for (y in 0 until height) {
            val o = y * (width + 1)
            raw[o] = 0 // filter: none
            System.arraycopy(data, y * width, raw, o + 1, width)
        }

        val deflater = Deflater(6)
        val compressed = ByteArrayOutputStream()
        try {
            deflater.setInput(raw)
            deflater.finish()
            val buf = ByteArray(64 * 1024)
            while (!deflater.finished()) {
                val n = deflater.deflate(buf)
                compressed.write(buf, 0, n)
            }
        } finally {
            deflater.end()
        }

        val out = ByteArrayOutputStream()
        out.write(SIGNATURE)
        val ihdr = ByteArrayOutputStream().apply {
            writeInt(width); writeInt(height)
            write(8); write(0); write(0); write(0); write(0) // depth 8, grayscale, deflate, filter 0, no interlace
        }.toByteArray()
        chunk(out, "IHDR", ihdr)
        chunk(out, "IDAT", compressed.toByteArray())
        chunk(out, "IEND", ByteArray(0))
        return out.toByteArray()
    }

    private fun chunk(out: ByteArrayOutputStream, type: String, body: ByteArray) {
        out.writeInt(body.size)
        val typeBytes = type.toByteArray(Charsets.US_ASCII)
        out.write(typeBytes)
        out.write(body)
        val crc = CRC32()
        crc.update(typeBytes)
        crc.update(body)
        out.writeInt(crc.value.toInt())
    }

    private fun ByteArrayOutputStream.writeInt(v: Int) {
        write((v ushr 24) and 0xFF); write((v ushr 16) and 0xFF); write((v ushr 8) and 0xFF); write(v and 0xFF)
    }
}
