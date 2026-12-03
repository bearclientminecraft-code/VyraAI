package com.vyra.eyetransfer.core.imageprocessing

import com.vyra.eyetransfer.core.utilities.Formatting
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SampleSizeAndFormatTest {
    @Test fun smallImageNotDownsampled() = assertEquals(1, SampleSize.calculate(1000, 800, 2048))

    @Test fun largeImageDownsampledToPowerOfTwo() {
        val s = SampleSize.calculate(12000, 9000, 2048)
        assertEquals(8, s)
        assertTrue(12000 / s <= 2048)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsInvalidMax() { SampleSize.calculate(100, 100, 0) }

    @Test fun extensions() {
        assertEquals("jpg", ImageFormats.extensionFor("image/jpeg"))
        assertEquals("png", ImageFormats.extensionFor("IMAGE/PNG"))
        assertEquals("heif", ImageFormats.extensionFor("image/heif"))
        assertEquals("img", ImageFormats.extensionFor(null))
        assertEquals("img", ImageFormats.extensionFor("application/pdf"))
    }

    @Test fun formatting() {
        assertEquals("12.0 MP", Formatting.megapixels(4000, 3000))
        assertEquals("1.5 MB", Formatting.fileSize(1_572_864))
        assertEquals("512 B", Formatting.fileSize(512))
    }
}
