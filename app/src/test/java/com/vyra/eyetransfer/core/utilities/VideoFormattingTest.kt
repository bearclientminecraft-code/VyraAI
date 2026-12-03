package com.vyra.eyetransfer.core.utilities

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Locale

class VideoFormattingTest {
    @Test fun durationUnderAnHour() {
        assertEquals("0:00", Formatting.duration(0))
        assertEquals("0:05", Formatting.duration(4_600))
        assertEquals("1:05", Formatting.duration(65_000))
        assertEquals("0:00", Formatting.duration(-10))
    }

    @Test fun durationFromOneHour() = assertEquals("1:02:03", Formatting.duration(3_723_000))

    @Test fun videoFormatLabels() {
        assertEquals("MP4", Formatting.videoFormatLabel("video/mp4"))
        assertEquals("MOV", Formatting.videoFormatLabel("video/quicktime"))
        assertEquals("WebM", Formatting.videoFormatLabel("video/webm"))
        assertEquals("AVI", Formatting.videoFormatLabel("video/x-avi"))
        assertEquals("Video", Formatting.videoFormatLabel(null))
    }

    @Test fun localizedUnitsAndDecimalSeparator() {
        assertEquals("1,5 МБ", Formatting.fileSize(1_572_864, Locale("ru"), "Б", "КБ", "МБ"))
        assertEquals("12,0 Мп", Formatting.megapixels(4000, 3000, Locale("ru"), "Мп"))
    }
}
