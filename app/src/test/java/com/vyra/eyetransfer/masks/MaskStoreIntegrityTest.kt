package com.vyra.eyetransfer.masks

import com.vyra.eyetransfer.analysis.SyntheticFace.EyeSpec
import com.vyra.eyetransfer.core.imageprocessing.ExifOrientation
import com.vyra.eyetransfer.core.json.MiniJson
import com.vyra.eyetransfer.core.masks.MaskEditor
import com.vyra.eyetransfer.core.masks.MaskRasterizer
import com.vyra.eyetransfer.core.masks.PngEncoder
import com.vyra.eyetransfer.data.masks.MaskLoadResult
import com.vyra.eyetransfer.data.masks.MaskStore
import com.vyra.eyetransfer.data.masks.SourceFingerprint
import com.vyra.eyetransfer.domain.masks.AlphaLayer
import com.vyra.eyetransfer.domain.masks.EditTarget
import com.vyra.eyetransfer.domain.masks.EyeLayer
import com.vyra.eyetransfer.domain.masks.MaskSet
import com.vyra.eyetransfer.domain.masks.RegionId
import com.vyra.eyetransfer.domain.masks.RegionKind
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files
import javax.imageio.ImageIO

/**
 * Export and reload of masks: coordinates must come back bit-for-bit, the PNGs must be the raster of
 * exactly those coordinates, and masks may only ever be served for the photo they were made for.
 * Photos are stand-in byte blobs (the store only hashes them); the masks come from synthetic landmarks.
 */
@Suppress("UNCHECKED_CAST")
class MaskStoreIntegrityTest {
    private lateinit var dir: File
    private lateinit var root: File
    private lateinit var store: MaskStore

    @Before fun setUp() {
        dir = Files.createTempDirectory("vyra-mask-integrity").toFile()
        root = File(dir, "eye_masks")
        store = MaskStore(root)
    }

    @After fun tearDown() { dir.deleteRecursively() }

    private fun photo(name: String, seed: Int, size: Int = 4096): File =
        File(dir, name).also { f -> f.writeBytes(ByteArray(size) { (it * 31 + seed).toByte() }) }

    private fun print(file: File, storedW: Int, storedH: Int, exif: Int): SourceFingerprint {
        val (ow, oh) = ExifOrientation.orientedSize(storedW, storedH, exif)
        return SourceFingerprint(MaskStore.sha256(file), file.length(), file.name, storedW, storedH, exif, ow, oh)
    }

    private fun masksScaled(w: Int, h: Int): MaskSet {
        fun spec(cx: Float) = EyeSpec(cx, 0.40f, 0.075f * w, 0.0225f * w, 0.0275f * w)
        val lm = MaskFixtures.landmarks(w, h, right = spec(0.35f), left = spec(0.65f))
        return MaskFixtures.masks(MaskFixtures.features(lm, w, h))
    }

    private fun rasterize(set: MaskSet, regionKey: String, layerKey: String): AlphaLayer? {
        val id = RegionId.fromKey(regionKey)!!
        return if (id.kind == RegionKind.EYE) {
            MaskRasterizer.eyeLayers(set.eye(id), set.imageWidth, set.imageHeight)[EyeLayer.entries.first { it.key == layerKey }]
        } else {
            MaskRasterizer.shapeLayer(set.shapeMask(id).shape, set.imageWidth, set.imageHeight)
        }
    }

    // ---- coordinates and pixels survive the file ----------------------------------------------------

    @Test fun everyExifOrientationRoundTripsExactlyAndEveryPngIsTheRasterOfTheLoadedMasks() {
        for (exif in 1..8) {
            val file = photo("p$exif.jpg", exif)
            val fp = print(file, 800, 600, exif) // stored 800x600; orientations 5..8 are shown 600x800
            assertEquals(ExifOrientation.swapsDimensions(exif), fp.orientedWidth == 600)
            val detected = masksScaled(fp.orientedWidth, fp.orientedHeight)
            val edited = MaskEditor.scale(
                MaskEditor.translate(detected, RegionId.LEFT_EYE, EditTarget.SHAPE, 7.5f, -3.25f)!!,
                RegionId.RIGHT_BROW, EditTarget.SHAPE, 1.07f, 0.93f
            )!!

            store.save(fp, edited, detected, now = 5L)
            val loaded = (store.load(fp) as MaskLoadResult.Loaded).document

            assertEquals("EXIF $exif: current", edited, loaded.current)
            assertEquals("EXIF $exif: detected", detected, loaded.detected)
            assertEquals(fp.orientedWidth, loaded.current.imageWidth)
            assertEquals(fp.orientedHeight, loaded.current.imageHeight)
            assertEquals(exif, loaded.source.exifOrientation)
            assertEquals(fp.sha256, loaded.source.sha256)

            for (l in loaded.layers) {
                val expected = rasterize(loaded.current, l.regionKey, l.layerKey)
                if (expected == null) { assertNull(l.file); continue }
                assertEquals("EXIF $exif ${l.regionKey}/${l.layerKey} rect", expected.rect, l.rect)
                val png = ImageIO.read(File(root, l.file!!))
                assertEquals(expected.rect.width, png.width); assertEquals(expected.rect.height, png.height)
                for (y in 0 until png.height) for (x in 0 until png.width) {
                    assertEquals(
                        "EXIF $exif ${l.regionKey}/${l.layerKey} at $x,$y",
                        expected.data[y * png.width + x].toInt() and 0xFF, png.raster.getSample(x, y, 0)
                    )
                }
            }
        }
    }

    @Test fun theTransferBlockRepeatsTheStoredCoordinatesExactly() {
        val file = photo("t.jpg", 3)
        val fp = print(file, 1200, 900, 1)
        val m = masksScaled(1200, 900)
        val edited = MaskEditor.translate(m, RegionId.LEFT_EYE, EditTarget.SHAPE, 4.25f, 1.5f)!!
        store.save(fp, edited, m)
        val json = MiniJson.parse(File(root, MaskStore.MANIFEST).readText()) as Map<String, Any?>
        val transfer = json["transfer"] as Map<String, Map<String, Any?>>
        val iris = transfer.getValue("left_eye")["iris"] as Map<String, Double>
        assertEquals(edited.leftEye.iris.center.x.toDouble(), iris.getValue("x"), 0.0)
        assertEquals(edited.leftEye.iris.center.y.toDouble(), iris.getValue("y"), 0.0)
        assertEquals(edited.leftEye.iris.radius.toDouble(), iris.getValue("r"), 0.0)
        val src = json["source"] as Map<String, Any?>
        assertEquals(1200L, src["orientedWidth"]); assertEquals(900L, src["orientedHeight"])
    }

    @Test fun awkwardFloatValuesSurviveTheFileBitForBit() {
        val file = photo("f.jpg", 4)
        val fp = print(file, 1000, 750, 1)
        val m = masksScaled(1000, 750)
        var cur = m
        for (d in listOf(0.1f, 1f / 3f, 0.333333f, 17.123457f, -0.7f, 2.5e-3f)) {
            cur = MaskEditor.translate(cur, RegionId.LEFT_EYE, EditTarget.SHAPE, d, -d / 7f)!!
        }
        cur = MaskEditor.scale(cur, RegionId.NOSE_BRIDGE, EditTarget.SHAPE, 1.0123457f, 0.98765433f)!!
        store.save(fp, cur, m)
        assertEquals(cur, (store.load(fp) as MaskLoadResult.Loaded).document.current)
    }

    // ---- masks belong to one photo ------------------------------------------------------------------

    @Test fun masksAreOnlyServedForThePhotoTheyWereMadeFor() {
        val a = photo("a.jpg", 1)
        val b = photo("b.jpg", 2) // same size and orientation, different content
        val fa = print(a, 800, 600, 1)
        val fb = print(b, 800, 600, 1)
        assertNotEquals(fa.sha256, fb.sha256)
        val ma = masksScaled(800, 600)
        val mb = MaskEditor.translate(ma, RegionId.LEFT_EYE, EditTarget.SHAPE, 20f, 0f)!!

        store.save(fa, ma, ma)
        assertTrue("photo B must not get A's masks", store.load(fb) is MaskLoadResult.SourceChanged)

        store.save(fb, mb, ma)
        assertTrue("photo A must not get B's masks", store.load(fa) is MaskLoadResult.SourceChanged)
        val forB = (store.load(fb) as MaskLoadResult.Loaded).document
        assertEquals(mb, forB.current)
        assertEquals(fb.sha256, forB.source.sha256)
    }

    @Test fun theSameContentUnderAnotherNameOrPathStillMatches() {
        val a = photo("a.jpg", 1)
        val copy = File(dir, "re-imported-copy.jpg").also { a.copyTo(it) }
        val m = masksScaled(800, 600)
        store.save(print(a, 800, 600, 1), m, m)
        assertTrue(store.load(print(copy, 800, 600, 1)) is MaskLoadResult.Loaded)
    }

    @Test fun aSaveThatFailsHalfWayNeverMixesTwoPhotos() {
        val fa = print(photo("a.jpg", 1), 800, 600, 1)
        val fb = print(photo("b.jpg", 2), 800, 600, 1)
        val ma = masksScaled(800, 600)
        val mb = MaskEditor.translate(ma, RegionId.RIGHT_EYE, EditTarget.SHAPE, -15f, 2f)!!
        store.save(fa, ma, ma)

        var files = 0
        try {
            store.save(fb, mb, ma, beforeEachFile = { if (++files == 3) throw IOException("disk full") })
            fail("expected the injected failure")
        } catch (e: IOException) { /* expected */ }

        assertEquals("A's masks are intact", ma, (store.load(fa) as MaskLoadResult.Loaded).document.current)
        assertTrue(store.load(fb) is MaskLoadResult.SourceChanged)
        assertFalse(File(dir, "eye_masks.new").exists())
    }

    // ---- damaged or hand-edited files are refused, not applied --------------------------------------

    private val fp: SourceFingerprint by lazy { print(photo("x.jpg", 9), 800, 600, 1) }
    private val m: MaskSet by lazy { masksScaled(800, 600) }

    private fun freshSave() {
        store.clear()
        store.save(fp, m, m)
        assertTrue(store.load(fp) is MaskLoadResult.Loaded)
    }

    private fun editManifest(block: (MutableMap<String, Any?>) -> Unit) {
        val f = File(root, MaskStore.MANIFEST)
        val doc = MiniJson.parse(f.readText()) as MutableMap<String, Any?>
        block(doc)
        f.writeText(MiniJson.stringify(doc))
    }

    private fun layerWithFile(doc: Map<String, Any?>): MutableMap<String, Any?> =
        (doc["layers"] as List<MutableMap<String, Any?>>).first { it["file"] != null && (it["width"] as Long) > 20L }

    private fun assertRefused(why: String) {
        assertEquals(why, MaskLoadResult.Unusable(newerVersion = false), store.load(fp))
        assertTrue("$why: files are left on disk", File(root, MaskStore.MANIFEST).isFile)
    }

    @Test fun maskSetOfAnotherSizeThanThePhotoIsRefused() {
        freshSave()
        editManifest { (it["current"] as MutableMap<String, Any?>)["imageWidth"] = 900L }
        assertRefused("current set is 900 wide, the photo 800")

        freshSave()
        editManifest { (it["detected"] as MutableMap<String, Any?>)["imageHeight"] = 700L }
        assertRefused("detected set is 700 high, the photo 600")
    }

    @Test fun layerFilesCannotEscapeTheMaskFolder() {
        for (bad in listOf("../masks.json", "png/../masks.json", "/etc/passwd", "png\\..\\masks.json")) {
            freshSave()
            editManifest { layerWithFile(it)["file"] = bad }
            assertRefused("file = $bad")
        }
    }

    @Test fun layerRectanglesOutsideThePhotoOrOfTheWrongSizeAreRefused() {
        freshSave()
        editManifest { layerWithFile(it)["x"] = 800L }
        assertRefused("layer starts at the right border of the photo")

        freshSave()
        editManifest { val l = layerWithFile(it); l["width"] = (l["width"] as Long) + 1L }
        assertRefused("PNG is narrower than the manifest says")

        freshSave()
        editManifest { layerWithFile(it)["y"] = -3L }
        assertRefused("negative position")
    }

    @Test fun missingOrDuplicatedLayerEntriesAreRefused() {
        freshSave()
        editManifest { (it["layers"] as MutableList<Any?>).removeAt(0) }
        assertRefused("a layer entry is missing")

        freshSave()
        editManifest { val l = it["layers"] as MutableList<Any?>; l[1] = l[0] }
        assertRefused("a layer entry appears twice")
    }

    @Test fun parametersOutsideTheEditorsRangesAreRefused() {
        freshSave()
        editManifest {
            val regions = (it["current"] as Map<String, Any?>)["regions"] as List<Map<String, Any?>>
            (regions[0]["params"] as MutableMap<String, Any?>)["lidBandRatio"] = 5.0
        }
        assertRefused("lid band 5.0 is far beyond the allowed maximum")
    }

    @Test fun aPngThatIsNotTheStatedSizeOrNotAPngAtAllIsRefused() {
        freshSave()
        val target = File(root, layerWithFileName())
        target.writeBytes(PngEncoder.encodeGray8(3, 3, ByteArray(9)))
        assertRefused("a valid PNG, but 3x3 instead of the stated size")

        freshSave()
        File(root, layerWithFileName()).writeBytes(ByteArray(300) { 7 })
        assertRefused("garbage instead of a PNG")

        freshSave()
        File(root, layerWithFileName()).writeBytes(ByteArray(10))
        assertRefused("a file shorter than a PNG header")
    }

    private fun layerWithFileName(): String {
        val doc = MiniJson.parse(File(root, MaskStore.MANIFEST).readText()) as Map<String, Any?>
        return layerWithFile(doc)["file"] as String
    }
}
