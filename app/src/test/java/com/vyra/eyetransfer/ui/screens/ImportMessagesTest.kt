package com.vyra.eyetransfer.ui.screens

import com.vyra.eyetransfer.R
import com.vyra.eyetransfer.core.imageprocessing.ImageMemoryException
import com.vyra.eyetransfer.domain.models.InvalidImageException
import com.vyra.eyetransfer.domain.models.InvalidReason
import com.vyra.eyetransfer.domain.models.InvalidVideoException
import com.vyra.eyetransfer.domain.models.InvalidVideoReason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.FileNotFoundException
import java.io.IOException

class ImportMessagesTest {
    @Test fun everyInvalidReasonHasItsOwnLocalizedMessage() {
        val ids = InvalidReason.values().map { ImportMessages.forThrowable(InvalidImageException(it, "raw")).id }
        assertEquals(InvalidReason.values().size, ids.toSet().size)
    }

    @Test fun invalidImageMessageComesFromResourcesNotFromRawText() {
        val m = ImportMessages.forThrowable(InvalidImageException(InvalidReason.CORRUPTED, "custom english text"))
        assertEquals(R.string.err_image_corrupted, m.id)
        assertTrue(m.args.isEmpty())
    }

    @Test fun rawExceptionTextIsNeverPartOfTheMessage() {
        val secret = "/data/user/0/secret/path"
        for (t in listOf<Throwable>(IOException(secret), FileNotFoundException(secret), SecurityException(secret), RuntimeException(secret))) {
            assertTrue(ImportMessages.forThrowable(t).args.isEmpty())
        }
    }

    @Test fun memoryProblemsAreExplained() {
        val a = ImportMessages.forThrowable(ImageMemoryException("x"))
        val b = ImportMessages.forThrowable(OutOfMemoryError())
        assertEquals(a, b)
        assertEquals(R.string.err_memory, a.id)
    }

    @Test fun videoFailuresAreMapped() {
        assertEquals(R.string.err_video_no_track, ImportMessages.forThrowable(InvalidVideoException(InvalidVideoReason.NO_VIDEO_TRACK)).id)
        assertEquals(R.string.err_video_unreadable, ImportMessages.forThrowable(InvalidVideoException(InvalidVideoReason.UNREADABLE)).id)
        assertEquals(R.string.err_file_empty, ImportMessages.forThrowable(InvalidVideoException(InvalidVideoReason.EMPTY)).id)
    }
}
