package com.vyra.eyetransfer.masks

import com.vyra.eyetransfer.core.masks.Geometry
import com.vyra.eyetransfer.core.masks.MaskPreview
import com.vyra.eyetransfer.core.masks.MaskRasterizer
import com.vyra.eyetransfer.domain.masks.EyeLayer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MaskRasterizerTest {
    private val m = MaskFixtures.masks()
    private val eye = m.leftEye
    private val layers = MaskRasterizer.eyeLayers(eye, m.imageWidth, m.imageHeight)

    @Test fun everyEyeLayerExistsAndLayersNestProperly() {
        for (l in EyeLayer.entries) assertNotNull("$l", layers[l])
        val sur = layers.getValue(EyeLayer.SURROUND)!!
        val r = sur.rect
        for (y in r.top until r.bottom step 3) for (x in r.left until r.right step 3) {
            val op = MaskFixtures.alpha(layers[EyeLayer.OPENING], x, y)
            val iris = MaskFixtures.alpha(layers[EyeLayer.IRIS], x, y)
            val pupil = MaskFixtures.alpha(layers[EyeLayer.PUPIL], x, y)
            val s = MaskFixtures.alpha(sur, x, y)
            assertTrue("iris inside opening at $x,$y", iris <= op)
            assertTrue("pupil inside iris at $x,$y", pupil <= iris)
            assertTrue("opening inside surround at $x,$y", op <= s)
        }
    }

    @Test fun openingFollowsTheEyelidShapeNotARectangle() {
        val op = layers.getValue(EyeLayer.OPENING)!!
        val polyArea = Geometry.area(Geometry.sampleClosed(eye.opening.points))
        assertEquals(polyArea.toDouble(), MaskFixtures.sum(op), polyArea * 0.02)
        val fill = MaskFixtures.sum(op) / (op.rect.width.toDouble() * op.rect.height)
        assertTrue("fill ratio $fill must be well below 1 (a rectangle would be 1)", fill in 0.5..0.9)
        assertEquals(0, MaskFixtures.alpha(op, op.rect.left, op.rect.top)) // bounding-box corner is empty
        assertEquals(0, MaskFixtures.alpha(op, op.rect.right - 1, op.rect.bottom - 1))
    }

    @Test fun irisIsClippedByTheLidsAndPupilStaysInsideIt() {
        val c = eye.iris.center
        val cx = c.x.toInt(); val cy = c.y.toInt()
        assertEquals(255, MaskFixtures.alpha(layers[EyeLayer.IRIS], cx, cy))
        assertEquals(255, MaskFixtures.alpha(layers[EyeLayer.PUPIL], cx, cy))
        // The iris (r = 55) is taller than the eye opening (half height 45): the part above the upper lid is not iris.
        assertEquals(0, MaskFixtures.alpha(layers[EyeLayer.IRIS], cx, (c.y - 52f).toInt()))
        val circle = Math.PI * eye.iris.radius * eye.iris.radius
        assertTrue(MaskFixtures.sum(layers[EyeLayer.IRIS]) < circle)
    }

    @Test fun lidsFormABandAroundTheOpeningWithoutCoveringIt() {
        val c = eye.iris.center
        assertEquals(0, MaskFixtures.alpha(layers[EyeLayer.EYELIDS], c.x.toInt(), c.y.toInt()))
        val upperLidPx = (c.y - 45f - 10f).toInt() // just above the upper lid edge, inside the 0.10 x width band
        assertTrue(MaskFixtures.alpha(layers[EyeLayer.EYELIDS], c.x.toInt(), upperLidPx) > 200)
    }

    @Test fun surroundReachFollowsTheParameter() {
        val wide = MaskRasterizer.eyeLayers(
            eye.copy(params = eye.params.copy(surroundRatio = 0.9f)), m.imageWidth, m.imageHeight
        ).getValue(EyeLayer.SURROUND)!!
        assertTrue(MaskFixtures.sum(wide) > MaskFixtures.sum(layers[EyeLayer.SURROUND]) * 1.5)
    }

    @Test fun browAndNoseBridgeMasksAreRealShapes() {
        for (shape in listOf(m.leftBrow.shape, m.rightBrow.shape, m.noseBridge.shape)) {
            val layer = MaskRasterizer.shapeLayer(shape, m.imageWidth, m.imageHeight)
            assertNotNull(layer)
            val polyArea = Geometry.area(Geometry.sampleClosed(shape.points))
            assertEquals(polyArea.toDouble(), MaskFixtures.sum(layer), polyArea * 0.02)
        }
    }

    @Test fun shapeOutsideThePhotoGivesNoMaskInsteadOfCrashing() {
        val far = com.vyra.eyetransfer.domain.masks.ClosedShape(
            listOf(
                com.vyra.eyetransfer.domain.masks.ShapePoint(com.vyra.eyetransfer.domain.masks.Pt(5000f, 5000f)),
                com.vyra.eyetransfer.domain.masks.ShapePoint(com.vyra.eyetransfer.domain.masks.Pt(5100f, 5000f)),
                com.vyra.eyetransfer.domain.masks.ShapePoint(com.vyra.eyetransfer.domain.masks.Pt(5100f, 5100f)),
                com.vyra.eyetransfer.domain.masks.ShapePoint(com.vyra.eyetransfer.domain.masks.Pt(5000f, 5100f))
            )
        )
        assertNull(MaskRasterizer.shapeLayer(far, m.imageWidth, m.imageHeight))
    }

    @Test fun previewColoursTheLayersAndLeavesTheRestTransparent() {
        val img = MaskPreview.eye(layers)!!
        val c = eye.iris.center
        val idx = (c.y.toInt() - img.rect.top) * img.rect.width + (c.x.toInt() - img.rect.left)
        assertTrue((img.argb[idx] ushr 24) > 0)
        assertEquals(0, img.argb[0] ushr 24) // bounding-box corner of the surround is outside the shape
    }
}
