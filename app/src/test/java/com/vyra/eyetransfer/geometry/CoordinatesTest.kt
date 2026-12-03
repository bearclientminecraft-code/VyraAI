package com.vyra.eyetransfer.geometry

import com.vyra.eyetransfer.core.geometry.Coordinates
import com.vyra.eyetransfer.core.geometry.RectF2
import com.vyra.eyetransfer.core.imageprocessing.ExifOrientation
import com.vyra.eyetransfer.core.imageprocessing.SampleSize
import com.vyra.eyetransfer.domain.analysis.PointF2
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CoordinatesTest {
    private val eps = 1e-4f

    private fun assertPoint(x: Float, y: Float, p: PointF2) {
        assertEquals(x, p.x, eps); assertEquals(y, p.y, eps)
    }

    @Test fun normalizedAndPixelsRoundTrip() {
        val px = Coordinates.toPixels(PointF2(0.25f, 0.8f), 4000, 3000)
        assertPoint(1000f, 2400f, px)
        assertPoint(0.25f, 0.8f, Coordinates.toNormalized(px.x, px.y, 4000, 3000))
    }

    @Test fun samePointInDifferentBitmapSizesOfOnePhoto() {
        // full photo 4000x3000, analysis bitmap 1000x750 (sample size 4), preview 500x375
        val full = PointF2(2000f, 1500f)
        val inAnalysis = Coordinates.rescale(full.x, full.y, 4000, 3000, 1000, 750)
        assertPoint(500f, 375f, inAnalysis)
        assertPoint(250f, 187.5f, Coordinates.rescale(inAnalysis.x, inAnalysis.y, 1000, 750, 500, 375))
    }

    @Test fun fitLandscapeImageInPortraitViewIsLetterboxed() {
        val r = Coordinates.fit(300f, 600f, 400, 200) // scale 0.75 -> 300 x 150, centred vertically
        assertEquals(RectF2(0f, 225f, 300f, 150f), r)
    }

    @Test fun fitPortraitImageInLandscapeViewIsPillarboxed() {
        val r = Coordinates.fit(600f, 300f, 200, 400) // scale 0.75 -> 150 x 300
        assertEquals(RectF2(225f, 0f, 150f, 300f), r)
    }

    @Test fun fitUpscalesSmallImagesLikeContentScaleFit() {
        val r = Coordinates.fit(800f, 800f, 100, 50)
        assertEquals(RectF2(0f, 200f, 800f, 400f), r)
    }

    @Test fun fitOfEmptyViewIsEmpty() {
        assertEquals(0f, Coordinates.fit(0f, 100f, 10, 10).width, 0f)
        assertEquals(0f, Coordinates.fit(100f, 100f, 0, 10).height, 0f)
    }

    @Test fun imageToViewHitsTheCornersAndCentreOfTheFittedImage() {
        val fit = Coordinates.fit(300f, 600f, 400, 200)
        assertPoint(0f, 225f, Coordinates.imageToView(PointF2(0f, 0f), fit))
        assertPoint(300f, 375f, Coordinates.imageToView(PointF2(1f, 1f), fit))
        assertPoint(150f, 300f, Coordinates.imageToView(PointF2(0.5f, 0.5f), fit))
    }

    @Test fun viewToImageIsTheInverse() {
        val fit = Coordinates.fit(360f, 280f, 3024, 4032)
        for (p in listOf(PointF2(0.1f, 0.2f), PointF2(0.5f, 0.5f), PointF2(0.93f, 0.71f))) {
            val v = Coordinates.imageToView(p, fit)
            assertPoint(p.x, p.y, Coordinates.viewToImage(v.x, v.y, fit))
        }
    }

    @Test fun aspectCheckAcceptsDownsampledBitmapsOfTheSamePhoto() {
        assertTrue(Coordinates.aspectMatches(1000, 750, 4000, 3000))
        assertTrue(Coordinates.aspectMatches(1512, 2016, 3024, 4032))
        assertTrue(Coordinates.aspectMatches(1001, 750, 4000, 3000)) // rounding from odd sizes
    }

    @Test fun aspectCheckRejectsAnUnrotatedBitmapOfARotatedPhoto() {
        // EXIF 6 phone photo: stored 4032x3024, displayed 3024x4032. A bitmap that skipped the rotation has the wrong shape.
        val (w, h) = ExifOrientation.orientedSize(4032, 3024, 6)
        assertEquals(3024 to 4032, w to h)
        assertFalse(Coordinates.aspectMatches(1008, 756, w, h))
        assertTrue(Coordinates.aspectMatches(756, 1008, w, h))
    }

    @Test fun aspectCheckOnRealSampleSizes() {
        for (orientation in 1..8) {
            val (w, h) = ExifOrientation.orientedSize(4000, 3000, orientation)
            val sample = SampleSize.calculate(4000, 3000, 1536)
            // OrientedDecoder decodes the stored bitmap with this sample size, then rotates it.
            val (bw, bh) = ExifOrientation.orientedSize(4000 / sample, 3000 / sample, orientation)
            assertTrue("orientation $orientation", Coordinates.aspectMatches(bw, bh, w, h))
        }
    }

    @Test fun aspectCheckRejectsInvalidSizes() {
        assertFalse(Coordinates.aspectMatches(0, 10, 10, 10))
        assertFalse(Coordinates.aspectMatches(10, 10, 10, 0))
    }
}
