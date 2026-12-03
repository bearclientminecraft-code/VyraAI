package com.vyra.eyetransfer

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import androidx.test.platform.app.InstrumentationRegistry
import com.vyra.eyetransfer.core.imageprocessing.ExifOrientation
import com.vyra.eyetransfer.core.imageprocessing.PreviewDecoder
import com.vyra.eyetransfer.core.imageprocessing.ProcessingImageLoader
import com.vyra.eyetransfer.data.image.LocalSourceImageRepository
import com.vyra.eyetransfer.data.storage.SourceImageStorage
import com.vyra.eyetransfer.domain.models.InvalidImageException
import com.vyra.eyetransfer.domain.models.InvalidReason
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.UUID

class SourceImageRepositoryTest {
    private lateinit var context: Context
    private lateinit var root: File
    private lateinit var repo: LocalSourceImageRepository
    private val created = mutableListOf<File>()

    @Before fun setUp() {
        context = InstrumentationRegistry.getInstrumentation().targetContext
        root = File(context.cacheDir, "vyra-test-${UUID.randomUUID()}")
        repo = newRepo()
    }

    @After fun tearDown() {
        root.deleteRecursively()
        created.forEach { it.delete() }
    }

    private fun newRepo() = LocalSourceImageRepository(context, SourceImageStorage(root))

    private fun blobs() = root.listFiles()!!.filter { it.name.startsWith("blob-") }
    private fun parts() = root.listFiles()!!.filter { it.name.endsWith(".part") }

    // ------------------------------------------------------------ image helpers

    private val palette = mapOf("TL" to Color.RED, "TR" to Color.GREEN, "BL" to Color.BLUE, "BR" to Color.YELLOW)

    private fun quadrantBitmap(w: Int, h: Int): Bitmap {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val p = Paint()
        p.color = Color.RED; c.drawRect(0f, 0f, w / 2f, h / 2f, p)
        p.color = Color.GREEN; c.drawRect(w / 2f, 0f, w.toFloat(), h / 2f, p)
        p.color = Color.BLUE; c.drawRect(0f, h / 2f, w / 2f, h.toFloat(), p)
        p.color = Color.YELLOW; c.drawRect(w / 2f, h / 2f, w.toFloat(), h.toFloat(), p)
        return bmp
    }

    private fun jpegBytes(bmp: Bitmap): ByteArray =
        ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.JPEG, 95, it) }.toByteArray()

    private fun pngBytes(bmp: Bitmap): ByteArray =
        ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()

    private fun write(name: String, bytes: ByteArray): Uri {
        val f = File(context.cacheDir, "${UUID.randomUUID()}-$name")
        f.writeBytes(bytes)
        created += f
        return Uri.fromFile(f)
    }

    private fun jpegUri(name: String, w: Int, h: Int, orientation: Int? = null): Uri {
        val bmp = quadrantBitmap(w, h)
        val uri = write(name, jpegBytes(bmp))
        bmp.recycle()
        if (orientation != null) {
            ExifInterface(uri.path!!).apply {
                setAttribute(ExifInterface.TAG_ORIENTATION, orientation.toString())
                saveAttributes()
            }
        }
        return uri
    }

    private fun nearestName(pixel: Int): String =
        palette.minByOrNull { (_, c) ->
            val dr = Color.red(pixel) - Color.red(c)
            val dg = Color.green(pixel) - Color.green(c)
            val db = Color.blue(pixel) - Color.blue(c)
            dr * dr + dg * dg + db * db
        }!!.key

    private fun reasonOf(r: Result<*>): InvalidReason? = (r.exceptionOrNull() as? InvalidImageException)?.reason

    // --------------------------------------------------------------------- tests

    @Test fun importsValidImageAndReadsMetadata() = runBlocking {
        val img = repo.import(jpegUri("a.jpg", 400, 300)).getOrThrow()
        assertEquals(400, img.width); assertEquals(300, img.height)
        assertEquals("JPEG", img.formatLabel)
        assertTrue(img.displayName.endsWith("a.jpg"))
        assertTrue(File(img.filePath).absolutePath.startsWith(root.absolutePath))
    }

    @Test fun storedCopyIsByteIdenticalToTheOriginal() = runBlocking {
        val uri = jpegUri("same.jpg", 640, 480, orientation = 6)
        val img = repo.import(uri).getOrThrow()
        fun sha(f: File) = MessageDigest.getInstance("SHA-256").digest(f.readBytes()).toList()
        assertEquals(sha(File(uri.path!!)), sha(File(img.filePath)))
    }

    @Test fun allEightExifOrientationsAreCorrectOnRealImages() = runBlocking {
        // Expected result corners were produced with Pillow's exif_transpose (see SOURCE of table in unit tests).
        val expected = mapOf(
            1 to listOf("TL", "TR", "BL", "BR"), 2 to listOf("TR", "TL", "BR", "BL"),
            3 to listOf("BR", "BL", "TR", "TL"), 4 to listOf("BL", "BR", "TL", "TR"),
            5 to listOf("TL", "BL", "TR", "BR"), 6 to listOf("BL", "TL", "BR", "TR"),
            7 to listOf("BR", "TR", "BL", "TL"), 8 to listOf("TR", "BR", "TL", "BL")
        )
        for (o in 1..8) {
            val img = repo.import(jpegUri("o$o.jpg", 400, 200, orientation = o)).getOrThrow()
            val (w, h) = ExifOrientation.orientedSize(400, 200, o)
            assertEquals("width for $o", w, img.width)
            assertEquals("height for $o", h, img.height)
            assertEquals(o, img.exifOrientation)
            val bmp = PreviewDecoder.decode(img.filePath, img.exifOrientation).bitmap
            assertEquals(w, bmp.width); assertEquals(h, bmp.height)
            fun at(fx: Float, fy: Float) = nearestName(bmp.getPixel((bmp.width * fx).toInt(), (bmp.height * fy).toInt()))
            assertEquals("orientation $o", expected[o], listOf(at(0.1f, 0.1f), at(0.9f, 0.1f), at(0.1f, 0.9f), at(0.9f, 0.9f)))
        }
    }

    @Test fun truncatedJpegIsRejected() = runBlocking {
        val bytes = jpegBytes(quadrantBitmap(800, 600))
        val r = repo.import(write("cut.jpg", bytes.copyOf(bytes.size / 2)))
        assertEquals(InvalidReason.TRUNCATED, reasonOf(r))
        assertNull(repo.load())
    }

    @Test fun corruptedPngIsRejected() = runBlocking {
        val bytes = pngBytes(quadrantBitmap(300, 300))
        bytes[bytes.size / 2] = (bytes[bytes.size / 2].toInt() xor 0xFF).toByte()
        assertEquals(InvalidReason.CORRUPTED, reasonOf(repo.import(write("bad.png", bytes))))
    }

    @Test fun unsupportedAndEmptyAndTinyFilesAreRejected() = runBlocking {
        assertEquals(InvalidReason.UNSUPPORTED_FORMAT, reasonOf(repo.import(write("a.gif", "GIF89a".toByteArray() + ByteArray(50)))))
        assertEquals(InvalidReason.UNSUPPORTED_FORMAT, reasonOf(repo.import(write("a.txt", "just text".toByteArray()))))
        assertEquals(InvalidReason.EMPTY, reasonOf(repo.import(write("empty.jpg", ByteArray(0)))))
        assertEquals(InvalidReason.DIMENSIONS, reasonOf(repo.import(jpegUri("tiny.jpg", 16, 16)).let { it }))
        assertNull(repo.load())
    }

    @Test fun successfulReplacementKeepsOnlyTheNewImage() = runBlocking {
        repo.import(jpegUri("one.jpg", 100, 100)).getOrThrow()
        repo.import(jpegUri("two.jpg", 200, 100)).getOrThrow()
        assertEquals(200, repo.load()?.width)
        assertEquals(1, blobs().size)
        assertTrue(parts().isEmpty())
    }

    @Test fun failedReplacementKeepsPreviousImage() = runBlocking {
        val first = repo.import(jpegUri("keep.jpg", 120, 90)).getOrThrow()
        val bytes = jpegBytes(quadrantBitmap(300, 300))
        assertTrue(repo.import(write("bad.jpg", bytes.copyOf(bytes.size / 3))).isFailure)
        for (r in listOf(repo, newRepo())) { // same instance and a "restarted" instance
            val loaded = r.load()
            assertNotNull(loaded)
            assertEquals(first.filePath, loaded!!.filePath)
            assertEquals(120, loaded.width)
        }
        assertEquals(1, blobs().size)
        assertTrue(parts().isEmpty())
    }

    @Test fun concurrentImportsAreSerialized() = runBlocking {
        val uris = (1..5).map { jpegUri("c$it.jpg", 200 + it * 40, 150) }
        val results = withContext(Dispatchers.Default) { uris.map { async { repo.import(it) } }.awaitAll() }
        assertTrue(results.all { it.isSuccess })
        val loaded = repo.load()!!
        assertTrue(loaded.width in listOf(240, 280, 320, 360, 400))
        assertEquals(1, blobs().size)
        assertTrue(parts().isEmpty())
    }

    @Test fun cancelledImportLeavesNoTemporaryFilesAndKeepsAValidImage() = runBlocking {
        repo.import(jpegUri("base.jpg", 200, 150)).getOrThrow()
        val big = jpegUri("big.jpg", 6000, 4000)
        val job = launch(Dispatchers.Default) { repo.import(big) }
        job.cancel()
        job.join()
        val loaded = repo.load()
        assertNotNull(loaded)
        assertTrue(loaded!!.width == 200 || loaded.width == 6000)
        assertTrue(parts().isEmpty())
        assertEquals(1, blobs().size)
    }

    @Test fun removalDeletesStoredImage() = runBlocking {
        val img = repo.import(jpegUri("rm.jpg", 100, 100)).getOrThrow()
        repo.remove()
        assertNull(repo.load())
        assertTrue(!File(img.filePath).exists())
        assertNull(newRepo().load())
    }

    @Test fun storageRecoversFromLeftoversOfACrash() = runBlocking {
        val img = repo.import(jpegUri("ok.jpg", 100, 100)).getOrThrow()
        File(root, "import-dead.part").writeBytes(ByteArray(10))
        File(root, "blob-orphan.jpg").writeBytes(ByteArray(10))
        val restarted = newRepo()
        assertEquals(img.filePath, restarted.load()!!.filePath)
        assertTrue(parts().isEmpty())
        assertEquals(1, blobs().size)
    }

    @Test fun largeImageImportsAndPreviewStaysSmall() = runBlocking {
        // 8000x6000 alpha-only PNG: 48 MB to build, tiny on disk, exercises down-sampled decoding.
        val bmp = Bitmap.createBitmap(8000, 6000, Bitmap.Config.ALPHA_8)
        val png = pngBytes(bmp)
        bmp.recycle()
        val img = repo.import(write("large.png", png)).getOrThrow()
        assertEquals(8000, img.width); assertEquals(6000, img.height)

        val preview = PreviewDecoder.decode(img.filePath, img.exifOrientation, 2048)
        assertTrue(preview.isDownscaled)
        assertTrue(maxOf(preview.bitmap.width, preview.bitmap.height) <= 2048)

        val processing = ProcessingImageLoader.load(img, maxLongSide = 1024)
        assertTrue(maxOf(processing.bitmap.width, processing.bitmap.height) <= 1024)
        assertTrue(!processing.isFullResolution)
        assertArrayEquals(png, File(img.filePath).readBytes()) // original bytes untouched
    }
}
