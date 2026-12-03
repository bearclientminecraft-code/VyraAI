package com.vyra.eyetransfer.core.imageprocessing

import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import javax.imageio.ImageIO
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExifOrientationTest {
    @Test fun normalIsIdentity() {
        assertTrue(ExifOrientation.transformFor(1).isIdentity)
        assertTrue(ExifOrientation.transformFor(0).isIdentity)
        assertTrue(ExifOrientation.transformFor(99).isIdentity)
        assertEquals(1, ExifOrientation.normalize(0))
        assertEquals(1, ExifOrientation.normalize(9))
        assertEquals(8, ExifOrientation.normalize(8))
    }

    @Test fun dimensionsSwapForQuarterTurns() {
        for (o in 5..8) assertEquals(3000 to 4000, ExifOrientation.orientedSize(4000, 3000, o))
        for (o in 1..4) assertEquals(4000 to 3000, ExifOrientation.orientedSize(4000, 3000, o))
    }

    @Test fun mirroredVariants() {
        for (o in listOf(2, 4, 5, 7)) assertTrue(ExifOrientation.transformFor(o).mirrorAfterRotation)
        for (o in listOf(1, 3, 6, 8)) assertFalse(ExifOrientation.transformFor(o).mirrorAfterRotation)
    }

    // ---- pixel-level check on a real raster ---------------------------------

    private val RED = 0xFF0000
    private val GREEN = 0x00FF00
    private val BLUE = 0x0000FF
    private val YELLOW = 0xFFFF00

    /** 8x4 image: TL red, TR green, BL blue, BR yellow, round-tripped through real PNG bytes. */
    private fun quadrantImage(): BufferedImage {
        val img = BufferedImage(8, 4, BufferedImage.TYPE_INT_RGB)
        for (y in 0 until 4) for (x in 0 until 8) {
            img.setRGB(x, y, if (y < 2) (if (x < 4) RED else GREEN) else (if (x < 4) BLUE else YELLOW))
        }
        val png = TestImages.png(img)
        return ImageIO.read(ByteArrayInputStream(png))
    }

    /** Same operation order PreviewDecoder performs with android.graphics.Matrix. */
    private fun apply(src: BufferedImage, orientation: Int): BufferedImage {
        val t = ExifOrientation.transformFor(orientation)
        var cur = src
        repeat(t.rotationDegrees / 90) {
            val w = cur.width
            val h = cur.height
            val out = BufferedImage(h, w, BufferedImage.TYPE_INT_RGB)
            for (y in 0 until h) for (x in 0 until w) out.setRGB(h - 1 - y, x, cur.getRGB(x, y)) // 90° clockwise
            cur = out
        }
        if (t.mirrorAfterRotation) {
            val out = BufferedImage(cur.width, cur.height, BufferedImage.TYPE_INT_RGB)
            for (y in 0 until cur.height) for (x in 0 until cur.width) out.setRGB(cur.width - 1 - x, y, cur.getRGB(x, y))
            cur = out
        }
        return cur
    }

    private fun name(rgb: Int): String = when (rgb and 0xFFFFFF) {
        RED -> "TL"; GREEN -> "TR"; BLUE -> "BL"; YELLOW -> "BR"; else -> "?"
    }

    /**
     * Expected corner contents (which source quadrant ends up top-left, top-right, bottom-left,
     * bottom-right) for EXIF 1..8. The table was produced independently with
     * Pillow's ImageOps.exif_transpose on a real image carrying each EXIF value.
     */
    private val expected = mapOf(
        1 to listOf("TL", "TR", "BL", "BR"),
        2 to listOf("TR", "TL", "BR", "BL"),
        3 to listOf("BR", "BL", "TR", "TL"),
        4 to listOf("BL", "BR", "TL", "TR"),
        5 to listOf("TL", "BL", "TR", "BR"),
        6 to listOf("BL", "TL", "BR", "TR"),
        7 to listOf("BR", "TR", "BL", "TL"),
        8 to listOf("TR", "BR", "TL", "BL")
    )

    @Test fun allEightOrientationsProduceTheSpecifiedImage() {
        for (o in 1..8) {
            val out = apply(quadrantImage(), o)
            val (w, h) = ExifOrientation.orientedSize(8, 4, o)
            assertEquals("size for $o", w to h, out.width to out.height)
            val corners = listOf(
                name(out.getRGB(0, 0)), name(out.getRGB(out.width - 1, 0)),
                name(out.getRGB(0, out.height - 1)), name(out.getRGB(out.width - 1, out.height - 1))
            )
            assertEquals("orientation $o", expected[o], corners)
        }
    }

    @Test fun describeCoversAllValues() {
        for (o in 1..8) assertTrue(ExifOrientation.describe(o).isNotBlank())
        assertEquals("Normal", ExifOrientation.describe(1))
        assertEquals("Rotated 90° clockwise", ExifOrientation.describe(6))
    }
}
