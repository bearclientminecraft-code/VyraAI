package com.vyra.eyetransfer.core.imageprocessing

import com.vyra.eyetransfer.domain.models.InvalidImageException
import com.vyra.eyetransfer.domain.models.InvalidReason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.util.Random

class ImageIntegrityTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun file(bytes: ByteArray, name: String = "img.bin"): File =
        File(tmp.root, name).also { it.writeBytes(bytes) }

    private fun reasonOf(bytes: ByteArray): InvalidReason? = try {
        ImageIntegrity.verify(file(bytes)); null
    } catch (e: InvalidImageException) {
        e.reason
    }

    private val jpeg by lazy { TestImages.jpeg(TestImages.noise(160, 120)) }
    private val progressive by lazy { TestImages.jpeg(TestImages.noise(160, 120, 2), progressive = true) }
    private val png by lazy { TestImages.png(TestImages.noise(96, 96, 3)) }

    @Test fun validJpegAndProgressiveJpeg() {
        assertEquals(DetectedFormat.JPEG, ImageIntegrity.verify(file(jpeg)))
        assertEquals(DetectedFormat.JPEG, ImageIntegrity.verify(file(progressive)))
    }

    @Test fun jpegWithAppendedDataIsStillValid() {
        // e.g. motion photos: a complete JPEG followed by a video payload
        val extra = ByteArray(5000).also { Random(7).nextBytes(it) }
        assertNull(reasonOf(jpeg + extra))
        assertNull(reasonOf(jpeg + ByteArray(64)))
    }

    @Test fun everyJpegTruncationIsDetected() {
        for (data in listOf(jpeg, progressive)) {
            val cuts = listOf(3, 20, data.size / 4, data.size / 2, data.size - 100, data.size - 2, data.size - 1)
            for (cut in cuts) {
                val reason = reasonOf(data.copyOf(cut))
                assertNotNull("cut at $cut of ${data.size} was not detected", reason)
            }
        }
    }

    @Test fun truncatedJpegReportsTruncated() {
        assertEquals(InvalidReason.TRUNCATED, reasonOf(jpeg.copyOf(jpeg.size / 2)))
    }

    @Test fun validPng() {
        assertEquals(DetectedFormat.PNG, ImageIntegrity.verify(file(png)))
        assertNull(reasonOf(png + byteArrayOf(1, 2, 3)))
    }

    @Test fun truncatedPng() {
        for (cut in listOf(9, 20, png.size / 2, png.size - 13, png.size - 1)) {
            assertNotNull("cut $cut", reasonOf(png.copyOf(cut)))
        }
        assertEquals(InvalidReason.TRUNCATED, reasonOf(png.copyOf(png.size / 2)))
    }

    @Test fun corruptedPngChecksumIsDetected() {
        val bad = png.copyOf()
        bad[bad.size / 2] = (bad[bad.size / 2].toInt() xor 0xFF).toByte()
        assertEquals(InvalidReason.CORRUPTED, reasonOf(bad))
    }

    @Test fun emptyFile() = assertEquals(InvalidReason.EMPTY, reasonOf(ByteArray(0)))

    @Test fun textFileIsUnsupported() =
        assertEquals(InvalidReason.UNSUPPORTED_FORMAT, reasonOf("hello, not an image".toByteArray()))

    @Test fun gifAndBmpAreUnsupportedWithClearMessage() {
        val gif = "GIF89a".toByteArray() + ByteArray(40)
        try {
            ImageIntegrity.verify(file(gif))
            throw AssertionError("GIF accepted")
        } catch (e: InvalidImageException) {
            assertEquals(InvalidReason.UNSUPPORTED_FORMAT, e.reason)
            assertEquals(true, e.message!!.contains("GIF"))
        }
        assertEquals(InvalidReason.UNSUPPORTED_FORMAT, reasonOf("BM".toByteArray() + ByteArray(60)))
    }

    private fun webp(declaredPayload: Int, actualPayload: Int): ByteArray {
        val bos = ByteArrayOutputStream()
        bos.write("RIFF".toByteArray())
        bos.write(
            byteArrayOf(
                (declaredPayload + 4).toByte(), ((declaredPayload + 4) shr 8).toByte(),
                ((declaredPayload + 4) shr 16).toByte(), ((declaredPayload + 4) shr 24).toByte()
            )
        )
        bos.write("WEBP".toByteArray())
        bos.write(ByteArray(actualPayload))
        return bos.toByteArray()
    }

    @Test fun webpSizeChecks() {
        assertNull(reasonOf(webp(1000, 1000)))
        assertEquals(InvalidReason.TRUNCATED, reasonOf(webp(1000, 400)))
    }

    private fun heif(vararg boxSizes: Int, brand: String = "heic"): ByteArray {
        val bos = ByteArrayOutputStream()
        val out = DataOutputStream(bos)
        out.writeInt(16); out.write("ftyp".toByteArray()); out.write(brand.toByteArray()); out.writeInt(0)
        for (size in boxSizes) {
            out.writeInt(size); out.write("mdat".toByteArray()); out.write(ByteArray(size - 8))
        }
        return bos.toByteArray()
    }

    @Test fun heifBoxWalk() {
        assertNull(reasonOf(heif(100, 200)))
        val full = heif(100, 200)
        assertEquals(InvalidReason.TRUNCATED, reasonOf(full.copyOf(full.size - 30)))
    }

    @Test fun dimensionLimits() {
        ImageIntegrity.validateDimensions(32, 32)
        ImageIntegrity.validateDimensions(8000, 6000)
        for ((w, h) in listOf(31 to 500, 500 to 10, 30_001 to 100, 20_000 to 20_000)) {
            try {
                ImageIntegrity.validateDimensions(w, h)
                throw AssertionError("$w x $h accepted")
            } catch (e: InvalidImageException) {
                assertEquals(InvalidReason.DIMENSIONS, e.reason)
            }
        }
    }
}
