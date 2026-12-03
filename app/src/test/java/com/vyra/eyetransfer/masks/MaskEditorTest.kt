package com.vyra.eyetransfer.masks

import com.vyra.eyetransfer.core.masks.Geometry
import com.vyra.eyetransfer.core.masks.MaskEditor
import com.vyra.eyetransfer.core.masks.MaskHistory
import com.vyra.eyetransfer.domain.masks.EditTarget
import com.vyra.eyetransfer.domain.masks.EyeLayerParams
import com.vyra.eyetransfer.domain.masks.Pt
import com.vyra.eyetransfer.domain.masks.PupilSource
import com.vyra.eyetransfer.domain.masks.RegionId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MaskEditorTest {
    private val m = MaskFixtures.masks()
    private val eyeId = RegionId.LEFT_EYE

    private fun bounds(set: com.vyra.eyetransfer.domain.masks.MaskSet, id: RegionId) =
        Geometry.bounds(Geometry.sampleClosed(set.outline(id).points))

    @Test fun movingAnEyeMovesOpeningIrisAndPupilTogether() {
        val r = MaskEditor.translate(m, eyeId, EditTarget.SHAPE, 20f, -10f)!!
        val e0 = m.leftEye; val e1 = r.leftEye
        assertEquals(e0.iris.center.x + 20f, e1.iris.center.x, 1e-3f)
        assertEquals(e0.pupil.center.y - 10f, e1.pupil.center.y, 1e-3f)
        assertEquals(e0.opening.points[3].p.x + 20f, e1.opening.points[3].p.x, 1e-3f)
        assertTrue(e1.edited)
        assertFalse(m.leftEye.edited) // the original set is not mutated
    }

    @Test fun moveIsClampedAtThePhotoEdgeInsteadOfLeavingIt() {
        val r = MaskEditor.translate(m, eyeId, EditTarget.SHAPE, 100000f, 0f)!!
        assertTrue(bounds(r, eyeId).right <= m.imageWidth + 0.01f)
        val l = MaskEditor.translate(m, eyeId, EditTarget.SHAPE, -100000f, 0f)!!
        assertTrue(bounds(l, eyeId).left >= -0.01f)
    }

    @Test fun scalingChangesWidthAndHeightIndependently() {
        val r = MaskEditor.scale(m, eyeId, EditTarget.SHAPE, 1.2f, 0.9f)!!
        val b0 = bounds(m, eyeId); val b1 = bounds(r, eyeId)
        assertEquals(b0.width * 1.2f, b1.width, b0.width * 0.01f)
        assertEquals(b0.height * 0.9f, b1.height, b0.height * 0.01f)
        assertEquals(m.leftEye.iris.radius * Math.sqrt(1.2 * 0.9).toFloat(), r.leftEye.iris.radius, 0.05f)
    }

    @Test fun irisAndPupilCanBeAdjustedSeparately() {
        val i = MaskEditor.translate(m, eyeId, EditTarget.IRIS, 5f, 0f)!!
        assertEquals(m.leftEye.iris.center.x + 5f, i.leftEye.iris.center.x, 1e-3f)
        assertEquals(m.leftEye.pupil.center.x + 5f, i.leftEye.pupil.center.x, 1e-3f) // pupil follows its iris
        assertEquals(m.leftEye.opening, i.leftEye.opening)
        val p = MaskEditor.scale(m, eyeId, EditTarget.PUPIL, 1.5f, 1.5f)!!
        assertEquals(PupilSource.MANUAL, p.leftEye.pupilSource)
        assertEquals(m.leftEye.iris, p.leftEye.iris)
    }

    @Test fun degenerateScaleIsRejected() {
        assertNull(MaskEditor.scale(m, eyeId, EditTarget.SHAPE, 0f, 1f))
        assertNull(MaskEditor.scale(m, eyeId, EditTarget.SHAPE, 1e-4f, 1e-4f)) // area collapses
        assertNull(MaskEditor.scale(m, eyeId, EditTarget.SHAPE, Float.NaN, 1f))
    }

    @Test fun draggingAPointReshapesAndSoftDragMovesNeighboursToo() {
        val idx = 4
        val target = Pt(m.leftEye.opening.points[idx].p.x, m.leftEye.opening.points[idx].p.y - 6f)
        val hard = MaskEditor.movePoint(m, eyeId, idx, target, softRadius = 0)!!
        val soft = MaskEditor.movePoint(m, eyeId, idx, target, softRadius = 2)!!
        assertEquals(target.y, hard.leftEye.opening.points[idx].p.y, 1e-3f)
        assertEquals(m.leftEye.opening.points[idx + 1], hard.leftEye.opening.points[idx + 1])
        assertNotEquals(m.leftEye.opening.points[idx + 1], soft.leftEye.opening.points[idx + 1])
    }

    @Test fun sharpCornersNeverFollowASoftDrag() {
        val corner = m.leftEye.opening.points.indexOfFirst { it.sharp }
        val neighbour = (corner + 1) % m.leftEye.opening.points.size
        val moved = MaskEditor.movePoint(m, eyeId, neighbour, Pt(m.leftEye.opening.points[neighbour].p.x, 0f + 560f), 3)!!
        assertEquals(m.leftEye.opening.points[corner], moved.leftEye.opening.points[corner])
    }

    @Test fun editThatMakesTheOutlineCrossItselfIsRejected() {
        val brow = RegionId.LEFT_BROW
        val pts = m.outline(brow).points
        // pull a point of one row far past the other row: the outline would cross itself
        val i = pts.indices.first { !pts[it].sharp && it in 1 until pts.size / 2 }
        val below = Pt(pts[i].p.x, pts.maxOf { it.p.y } + 120f)
        assertNull(MaskEditor.movePoint(m, brow, i, below, 0))
    }

    @Test fun pointsCannotBeDraggedOutOfThePhoto() {
        val r = MaskEditor.movePoint(m, eyeId, 4, Pt(-500f, -500f), 0)!!
        assertTrue(r.leftEye.opening.points.all { it.p.x >= 0f && it.p.y >= 0f })
    }

    @Test fun pointsCanBeAddedAndRemovedButCornersStay() {
        val added = MaskEditor.insertPointAfter(m, eyeId, 2)!!
        assertEquals(m.leftEye.opening.points.size + 1, added.leftEye.opening.points.size)
        val removed = MaskEditor.removePoint(added, eyeId, 3)!!
        assertEquals(m.leftEye.opening.points.size, removed.leftEye.opening.points.size)
        val corner = m.leftEye.opening.points.indexOfFirst { it.sharp }
        assertNull(MaskEditor.removePoint(m, eyeId, corner))
        var s = m
        // shrink a brow (10 points) down to the minimum: removal must stop there
        var guard = 0
        while (guard++ < 20) {
            val idx = s.leftBrow.shape.points.indexOfFirst { !it.sharp }
            s = MaskEditor.removePoint(s, RegionId.LEFT_BROW, idx) ?: break
        }
        assertEquals(MaskEditor.MIN_CONTROL_POINTS, s.leftBrow.shape.points.size)
    }

    @Test fun parametersAreClamped() {
        val r = MaskEditor.withParams(m, eyeId, EyeLayerParams(lidBandRatio = 5f, surroundRatio = -1f, edgeSoftnessPx = 100f))!!
        assertEquals(EyeLayerParams.MAX_LID_BAND, r.leftEye.params.lidBandRatio, 0f)
        assertEquals(EyeLayerParams.MIN_SURROUND, r.leftEye.params.surroundRatio, 0f)
        assertEquals(EyeLayerParams.MAX_SOFTNESS, r.leftEye.params.edgeSoftnessPx, 0f)
        assertNull(MaskEditor.withParams(m, RegionId.NOSE_BRIDGE, EyeLayerParams()))
    }

    @Test fun eachSideIsEditedIndependently() {
        val r = MaskEditor.translate(m, RegionId.RIGHT_EYE, EditTarget.SHAPE, 15f, 0f)!!
        assertEquals(m.leftEye, r.leftEye)
        assertNotEquals(m.rightEye, r.rightEye)
        val b = MaskEditor.translate(m, RegionId.RIGHT_BROW, EditTarget.SHAPE, 0f, 5f)!!
        assertEquals(m.leftBrow, b.leftBrow); assertEquals(m.noseBridge, b.noseBridge)
    }

    @Test fun resetRestoresOnlyTheChosenRegion() {
        var s = MaskEditor.translate(m, eyeId, EditTarget.SHAPE, 15f, 0f)!!
        s = MaskEditor.translate(s, RegionId.RIGHT_EYE, EditTarget.SHAPE, 9f, 0f)!!
        val r = MaskEditor.resetRegion(s, eyeId, m)
        assertEquals(m.leftEye, r.leftEye)
        assertEquals(s.rightEye, r.rightEye)
    }

    @Test fun historySupportsUndoRedoAndDropsTheRedoBranch() {
        val a = m
        val b = MaskEditor.translate(a, eyeId, EditTarget.SHAPE, 5f, 0f)!!
        val c = MaskEditor.translate(b, eyeId, EditTarget.SHAPE, 5f, 0f)!!
        var h = MaskHistory(a).push(b).push(c)
        assertEquals(c, h.present)
        h = h.undo(); assertEquals(b, h.present)
        h = h.undo(); assertEquals(a, h.present); assertFalse(h.canUndo)
        h = h.redo(); assertEquals(b, h.present)
        val d = MaskEditor.translate(b, eyeId, EditTarget.SHAPE, 0f, 7f)!!
        h = h.push(d)
        assertFalse(h.canRedo)
        assertNotNull(h.undo().present)
        assertEquals(h, h.push(d)) // pushing an unchanged set is a no-op
    }
}
