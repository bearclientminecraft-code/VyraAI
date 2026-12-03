package com.vyra.eyetransfer.masks

import com.vyra.eyetransfer.analysis.SyntheticFace.EyeSpec
import com.vyra.eyetransfer.core.masks.Geometry
import com.vyra.eyetransfer.core.masks.MaskRasterizer
import com.vyra.eyetransfer.domain.masks.EyeLayer
import com.vyra.eyetransfer.domain.masks.EyeLayerParams
import com.vyra.eyetransfer.domain.masks.MaskSet
import com.vyra.eyetransfer.domain.masks.RegionId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Mask geometry over many photo sizes and aspect ratios. The landmarks are SYNTHETIC test input
 * (eyes proportional to the photo width); they check how geometry is carried through the
 * landmarks -> features -> masks -> raster chain, not how well a detector finds real faces.
 */
class MaskScenariosTest {
    private fun spec(cx: Float, w: Int) = EyeSpec(cx, 0.40f, 0.075f * w, 0.0225f * w, 0.0275f * w)

    private fun masksFor(w: Int, h: Int): MaskSet {
        val lm = MaskFixtures.landmarks(w, h, right = spec(0.35f, w), left = spec(0.65f, w))
        return MaskFixtures.masks(MaskFixtures.features(lm, w, h))
    }

    /** Phone and camera sizes, landscape, portrait (what EXIF 6/8 produce), square, panorama. */
    private val sizes = listOf(
        640 to 480, 1280 to 720, 1000 to 1000, 480 to 640, 720 to 1280, 4032 to 3024, 3024 to 4032, 3840 to 1080
    )

    @Test fun everyRegionIsAValidOutlineInsideThePhotoAtEverySizeAndAspect() {
        for ((w, h) in sizes) {
            val m = masksFor(w, h)
            assertEquals(w, m.imageWidth); assertEquals(h, m.imageHeight)
            for (id in RegionId.entries) {
                val shape = m.outline(id)
                assertTrue("$w x $h $id is a simple outline", Geometry.isSimple(Geometry.sampleClosed(shape.points)))
                for (sp in shape.points) {
                    assertTrue("$w x $h $id point inside the photo", sp.p.x in 0f..w.toFloat() && sp.p.y in 0f..h.toFloat())
                }
            }
            for (e in listOf(m.leftEye, m.rightEye)) {
                assertTrue(e.iris.center.x in 0f..w.toFloat() && e.iris.center.y in 0f..h.toFloat())
                assertTrue(e.pupil.radius in 0f..e.iris.radius)
            }
        }
    }

    private fun normalized(m: MaskSet): List<Float> = buildList {
        for (id in RegionId.entries) for (sp in m.outline(id).points) {
            add(sp.p.x / m.imageWidth); add(sp.p.y / m.imageHeight)
        }
        for (e in listOf(m.leftEye, m.rightEye)) {
            add(e.iris.center.x / m.imageWidth); add(e.iris.center.y / m.imageHeight)
            add(e.iris.radius / m.imageWidth)
        }
    }

    @Test fun theSameFaceGivesTheSameNormalizedMasksAtAnyResolution() {
        for ((small, large) in listOf((640 to 480) to (4032 to 3024), (1280 to 720) to (3840 to 2160))) {
            val a = normalized(masksFor(small.first, small.second))
            val b = normalized(masksFor(large.first, large.second))
            assertEquals(a.size, b.size)
            for (i in a.indices) assertEquals("value $i for $small vs $large", a[i], b[i], 1e-4f)
        }
    }

    @Test fun theRasterizedIrisIsCentredOnTheIrisCircleAtEverySize() {
        // Pixel i covers [i, i+1): the coverage-weighted centroid of the (symmetrically clipped) iris layer
        // must be the iris centre, which proves mask pixels and outline coordinates share one convention.
        for ((w, h) in sizes) {
            val eye = masksFor(w, h).leftEye
            val iris = MaskRasterizer.eyeLayers(eye, w, h).getValue(EyeLayer.IRIS)
            assertNotNull("$w x $h iris layer", iris)
            iris!!
            var sum = 0.0; var sx = 0.0; var sy = 0.0
            for (y in 0 until iris.rect.height) for (x in 0 until iris.rect.width) {
                val a = (iris.data[y * iris.rect.width + x].toInt() and 0xFF) / 255.0
                sum += a
                sx += a * (iris.rect.left + x + 0.5)
                sy += a * (iris.rect.top + y + 0.5)
            }
            assertEquals("$w x $h x", eye.iris.center.x.toDouble(), sx / sum, 0.3)
            assertEquals("$w x $h y", eye.iris.center.y.toDouble(), sy / sum, 0.3)
            assertTrue(iris.rect.left >= 0 && iris.rect.top >= 0 && iris.rect.right <= w && iris.rect.bottom <= h)
        }
    }

    @Test fun maskLayersNeverLeaveThePhotoEvenForAnEyeAtTheBorder() {
        val m = MaskFixtures.masks()
        // an eye pushed against the left border, with the widest allowed surround
        val moved = com.vyra.eyetransfer.core.masks.MaskEditor.translate(
            m, RegionId.RIGHT_EYE, com.vyra.eyetransfer.domain.masks.EditTarget.SHAPE, -1e5f, 0f
        )!!
        val eye = moved.rightEye.copy(params = EyeLayerParams(0.4f, 1.5f, 12f))
        for ((layer, a) in MaskRasterizer.eyeLayers(eye, m.imageWidth, m.imageHeight)) {
            if (a == null) continue
            assertTrue("$layer inside photo", a.rect.left >= 0 && a.rect.top >= 0 && a.rect.right <= m.imageWidth && a.rect.bottom <= m.imageHeight)
        }
    }

    @Test fun surroundAlwaysContainsTheLidBandEvenWhenTheUserShrinksIt() {
        // Regression: with lid band 0.40 and surround 0.10 the lids used to stick out of the "surround" layer.
        val m = MaskFixtures.masks()
        val eye = m.leftEye.copy(params = EyeLayerParams(lidBandRatio = 0.40f, surroundRatio = 0.10f, edgeSoftnessPx = 1f))
        val layers = MaskRasterizer.eyeLayers(eye, m.imageWidth, m.imageHeight)
        val lids = layers.getValue(EyeLayer.EYELIDS)!!
        val sur = layers.getValue(EyeLayer.SURROUND)!!
        var checked = 0
        for (y in lids.rect.top until lids.rect.bottom step 2) for (x in lids.rect.left until lids.rect.right step 2) {
            val l = MaskFixtures.alpha(lids, x, y)
            if (l == 0) continue
            checked++
            assertTrue("lids $l inside surround ${MaskFixtures.alpha(sur, x, y)} at $x,$y", l <= MaskFixtures.alpha(sur, x, y))
        }
        assertTrue(checked > 1000)
    }
}
