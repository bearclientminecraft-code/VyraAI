package com.vyra.eyetransfer.masks

import com.vyra.eyetransfer.core.json.MiniJson
import com.vyra.eyetransfer.core.masks.MaskEditor
import com.vyra.eyetransfer.data.masks.MaskDocument
import com.vyra.eyetransfer.data.masks.MaskFormatException
import com.vyra.eyetransfer.data.masks.MaskLoadResult
import com.vyra.eyetransfer.data.masks.MaskManifest
import com.vyra.eyetransfer.data.masks.MaskStore
import com.vyra.eyetransfer.data.masks.SourceFingerprint
import com.vyra.eyetransfer.domain.masks.EditTarget
import com.vyra.eyetransfer.domain.masks.RegionId
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import javax.imageio.ImageIO

class MaskStoreTest {
    private lateinit var dir: File
    private lateinit var root: File
    private lateinit var store: MaskStore
    private lateinit var photo: File

    private val masks = MaskFixtures.masks()
    private val edited = MaskEditor.translate(masks, RegionId.LEFT_EYE, EditTarget.SHAPE, 12f, -4f)!!

    @Before fun setUp() {
        dir = Files.createTempDirectory("vyra-masks").toFile()
        root = File(dir, "eye_masks")
        store = MaskStore(root)
        photo = File(dir, "photo.jpg").also { f -> f.writeBytes(ByteArray(4096) { (it * 31).toByte() }) }
    }

    @After fun tearDown() { dir.deleteRecursively() }

    private fun fp(sha: String = MaskStore.sha256(photo), orientation: Int = 1, w: Int = MaskFixtures.W, h: Int = MaskFixtures.H) =
        SourceFingerprint(sha, photo.length(), "photo.jpg", w, h, orientation, w, h)

    @Test fun manifestRoundTripKeepsEveryNumberExactly() {
        val doc = store.save(fp(), edited, masks, now = 1000L)
        val back = MaskManifest.decode(File(root, MaskStore.MANIFEST).readText())
        assertEquals(edited, back.current)
        assertEquals(masks, back.detected)
        assertEquals(doc.layers, back.layers)
        assertEquals(1000L, back.createdAt)
    }

    @Test fun savedFileHoldsCoordinatesForTheTransferStage() {
        store.save(fp(), edited, masks)
        @Suppress("UNCHECKED_CAST")
        val json = MiniJson.parse(File(root, MaskStore.MANIFEST).readText()) as Map<String, Any?>
        @Suppress("UNCHECKED_CAST")
        val transfer = json["transfer"] as Map<String, Map<String, Any?>>
        assertEquals(RegionId.entries.map { it.key }.toSet(), transfer.keys)
        val eye = transfer.getValue("left_eye")
        for (k in listOf("bounds", "centroid", "outerCorner", "innerCorner", "axisAngleRad", "widthPx", "iris", "pupil", "pupilSource")) {
            assertTrue("left_eye.$k", eye.containsKey(k))
        }
        // outer corner = the one farther from the nose bridge: for the subject's left eye (image right) that is the larger x
        @Suppress("UNCHECKED_CAST")
        val outer = eye["outerCorner"] as Map<String, Double>
        @Suppress("UNCHECKED_CAST")
        val inner = eye["innerCorner"] as Map<String, Double>
        assertTrue(outer.getValue("x") > inner.getValue("x"))
        assertEquals("oriented", (json["coordinateSpace"] as String).substringBefore("-"))
    }

    @Test fun everyMaskIsAnEightBitPngWithItsPositionAndNotARectangleOfOnes() {
        val doc = store.save(fp(), masks, masks)
        val l = doc.layers.first { it.regionKey == "left_eye" && it.layerKey == "opening" }
        val png = ImageIO.read(File(root, l.file!!))
        assertEquals(l.rect!!.width, png.width); assertEquals(l.rect!!.height, png.height)
        assertEquals(1, png.colorModel.numComponents); assertEquals(8, png.colorModel.getComponentSize(0))
        val values = HashSet<Int>()
        for (y in 0 until png.height step 2) for (x in 0 until png.width step 2) values += png.raster.getSample(x, y, 0)
        assertTrue("soft edge values expected", values.size > 3)
        assertEquals(0, png.raster.getSample(0, 0, 0))
        assertEquals(2 * 5 + 3, doc.layers.size) // 2 eyes x 5 layers + 2 brows + nose bridge
    }

    @Test fun savedMasksLoadBackForTheSamePhoto() {
        store.save(fp(), edited, masks)
        val r = store.load(fp()) as MaskLoadResult.Loaded
        assertEquals(edited, r.document.current)
        assertEquals(masks, r.document.detected)
    }

    @Test fun masksOfAnotherPhotoOrOrientationAreNotUsed() {
        store.save(fp(), edited, masks)
        assertTrue(store.load(fp(sha = "0".repeat(64))) is MaskLoadResult.SourceChanged)
        assertTrue(store.load(fp(orientation = 6)) is MaskLoadResult.SourceChanged)
        assertTrue(store.load(fp(w = 1500, h = 2000)) is MaskLoadResult.SourceChanged)
        assertTrue(File(root, MaskStore.MANIFEST).isFile) // kept on disk, not deleted
    }

    @Test fun nothingSavedMeansNone() = assertTrue(store.load(fp()) is MaskLoadResult.None)

    @Test fun saveNeverTouchesTheOriginalPhoto() {
        val before = photo.readBytes(); val modified = photo.lastModified()
        store.save(fp(), edited, masks)
        store.load(fp())
        assertArrayEquals(before, photo.readBytes())
        assertEquals(modified, photo.lastModified())
    }

    @Test fun maskSizeMustMatchTheOrientedPhoto() {
        try {
            store.save(fp(w = 1000, h = 1000), masks, masks)
            fail("expected IllegalArgumentException")
        } catch (e: IllegalArgumentException) { /* expected */ }
        assertFalse(root.exists())
    }

    @Test fun failedSaveKeepsThePreviousSetAndLeavesNoStagingFolder() {
        store.save(fp(), masks, masks, now = 1L)
        var calls = 0
        try {
            store.save(fp(), edited, masks, now = 2L, beforeEachFile = { if (++calls == 3) throw java.io.IOException("disk full") })
            fail("expected IOException")
        } catch (e: java.io.IOException) { /* expected */ }
        val r = store.load(fp()) as MaskLoadResult.Loaded
        assertEquals(masks, r.document.current)
        assertFalse(File(dir, "eye_masks.new").exists())
    }

    @Test fun interruptedSwapIsRepairedOnTheNextLoad() {
        store.save(fp(), masks, masks)
        // crash right after "<root> -> <root>.old" and before "<root>.new -> <root>"
        assertTrue(root.renameTo(File(dir, "eye_masks.old")))
        assertFalse(root.exists())
        val r = store.load(fp())
        assertTrue(r is MaskLoadResult.Loaded)
        assertTrue(root.isDirectory)
    }

    @Test fun damagedOrNewerFilesAreReportedAndLeftAlone() {
        store.save(fp(), masks, masks)
        val manifest = File(root, MaskStore.MANIFEST)
        val good = manifest.readText()
        manifest.writeText("{ not json")
        assertEquals(MaskLoadResult.Unusable(false), store.load(fp()))
        manifest.writeText(good.replace("\"schemaVersion\":1", "\"schemaVersion\":99"))
        assertEquals(MaskLoadResult.Unusable(true), store.load(fp()))
        manifest.writeText(good)
        File(root, "png").listFiles()!!.first().delete()
        assertEquals(MaskLoadResult.Unusable(false), store.load(fp())) // a referenced PNG is missing
    }

    @Test fun decodeRejectsPointsOutsideThePhoto() {
        store.save(fp(), masks, masks)
        val text = File(root, MaskStore.MANIFEST).readText()
        val doc = MaskManifest.decode(text)
        assertNotNull(doc)
        val bad = text.replaceFirst("\"imageWidth\":2000", "\"imageWidth\":100")
        try {
            MaskManifest.decode(bad)
            fail("expected MaskFormatException")
        } catch (e: MaskFormatException) { /* expected */ }
    }

    @Test fun portraitPhotoWithExifOrientationRoundTrips() {
        // stored 3000x2000, EXIF 6 -> shown 2000x3000; masks are in the shown (oriented) space
        val f = MaskFixtures.features(MaskFixtures.landmarks(2000, 3000), 2000, 3000)
        val set = MaskFixtures.masks(f)
        val print = SourceFingerprint(MaskStore.sha256(photo), photo.length(), "p.jpg", 3000, 2000, 6, 2000, 3000)
        store.save(print, set, set)
        val r = store.load(print) as MaskLoadResult.Loaded
        assertEquals(2000, r.document.current.imageWidth); assertEquals(3000, r.document.current.imageHeight)
        assertEquals(6, r.document.source.exifOrientation)
    }

    @Test fun clearRemovesOnlyTheMasks() {
        store.save(fp(), masks, masks)
        store.clear()
        assertFalse(root.exists()); assertTrue(photo.isFile)
    }

    @Test fun documentCopyKeepsCreatedAtAcrossSaves() {
        store.save(fp(), masks, masks, now = 10L)
        val second: MaskDocument = store.save(fp(), edited, masks, now = 20L)
        assertEquals(10L, second.createdAt); assertEquals(20L, second.updatedAt)
    }
}
