package com.vyra.eyetransfer.masks

import com.vyra.eyetransfer.core.masks.Geometry
import com.vyra.eyetransfer.core.masks.PngEncoder
import com.vyra.eyetransfer.core.masks.ViewTransform
import com.vyra.eyetransfer.domain.masks.Pt
import com.vyra.eyetransfer.domain.masks.ShapePoint
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import javax.imageio.ImageIO

class GeometryAndPngTest {
    private val square = listOf(Pt(0f, 0f), Pt(10f, 0f), Pt(10f, 10f), Pt(0f, 10f))

    @Test fun areaAndCentroidOfSquare() {
        assertEquals(100f, Geometry.area(square), 1e-4f)
        val c = Geometry.centroid(square)
        assertEquals(5f, c.x, 1e-4f); assertEquals(5f, c.y, 1e-4f)
    }

    @Test fun splineGoesThroughEveryControlPoint() {
        val pts = square.mapIndexed { i, p -> ShapePoint(p, sharp = i == 0) }
        val per = 8
        val poly = Geometry.sampleClosed(pts, per)
        assertEquals(pts.size * per, poly.size)
        pts.forEachIndexed { i, sp ->
            assertEquals(sp.p.x, poly[i * per].x, 1e-4f)
            assertEquals(sp.p.y, poly[i * per].y, 1e-4f)
        }
    }

    @Test fun simplePolygonIsAcceptedAndBowTieRejected() {
        assertTrue(Geometry.isSimple(square))
        val bowTie = listOf(Pt(0f, 0f), Pt(10f, 10f), Pt(10f, 0f), Pt(0f, 10f))
        assertFalse(Geometry.isSimple(bowTie))
    }

    @Test fun pngRoundTripKeepsEveryPixel() {
        val w = 7; val h = 5
        val data = ByteArray(w * h) { (it * 37 % 256).toByte() }
        val png = PngEncoder.encodeGray8(w, h, data)
        val img = ImageIO.read(ByteArrayInputStream(png))
        assertEquals(w, img.width); assertEquals(h, img.height)
        val back = ByteArray(w * h)
        for (y in 0 until h) for (x in 0 until w) back[y * w + x] = img.raster.getSample(x, y, 0).toByte()
        assertArrayEquals(data, back)
    }

    @Test(expected = IllegalArgumentException::class)
    fun pngRejectsWrongDataSize() {
        PngEncoder.encodeGray8(4, 4, ByteArray(15))
    }

    @Test fun viewTransformRoundTripAndLetterbox() {
        val t = ViewTransform(2000, 1000, 400f, 400f, scale = 2.5f, offsetX = 30f, offsetY = -12f)
        for ((x, y) in listOf(0f to 0f, 1999f to 999f, 700f to 321f)) {
            val v = t.toView(x, y)
            val back = t.toImage(v.x, v.y)
            assertEquals(x, back.x, 1e-2f); assertEquals(y, back.y, 1e-2f)
        }
        // 2:1 photo in a square box at 1x: fitted width 400, so one image pixel is 0.2 view pixels.
        val plain = ViewTransform(2000, 1000, 400f, 400f)
        assertEquals(0.2f, plain.pixelSize, 1e-6f)
        assertEquals(100f, plain.toView(0f, 0f).y, 1e-3f) // letterbox bar above the picture
    }
}
