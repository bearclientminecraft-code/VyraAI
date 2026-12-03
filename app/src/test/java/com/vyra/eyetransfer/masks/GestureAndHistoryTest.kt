package com.vyra.eyetransfer.masks

import com.vyra.eyetransfer.core.masks.Geometry
import com.vyra.eyetransfer.core.masks.GestureMapping
import com.vyra.eyetransfer.core.masks.MaskEditor
import com.vyra.eyetransfer.core.masks.MaskHistory
import com.vyra.eyetransfer.domain.masks.EditTarget
import com.vyra.eyetransfer.domain.masks.EyeLayerParams
import com.vyra.eyetransfer.domain.masks.MaskSet
import com.vyra.eyetransfer.domain.masks.RegionId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** Manual correction as the editor drives it: total travel from the gesture's base set, one history step per gesture. */
class GestureAndHistoryTest {
    private val base = MaskFixtures.masks()
    private val id = RegionId.LEFT_EYE

    // ---- GestureMapping ----------------------------------------------------------------------------

    @Test fun scaleFactorIsSymmetricAndClamped() {
        val k = 100f
        assertEquals(1f, GestureMapping.scaleFactor(0f, k), 0f)
        assertEquals(2f, GestureMapping.scaleFactor(100f, k), 1e-5f)
        assertEquals(0.5f, GestureMapping.scaleFactor(-100f, k), 1e-5f)
        // out and back by the same travel is exactly "no change" (no drift between the two directions)
        assertEquals(1f, GestureMapping.scaleFactor(37f, k) * GestureMapping.scaleFactor(-37f, k), 1e-5f)
        assertEquals(GestureMapping.MAX_FACTOR, GestureMapping.scaleFactor(1e6f, k), 0f)
        assertEquals(GestureMapping.MIN_FACTOR, GestureMapping.scaleFactor(-1e6f, k), 0f)
    }

    @Test fun nonsenseInputGivesNeutralValuesInsteadOfNaN() {
        assertEquals(1f, GestureMapping.scaleFactor(Float.NaN, 100f), 0f)
        assertEquals(1f, GestureMapping.scaleFactor(10f, 0f), 0f)
        assertEquals(0f, GestureMapping.viewToImageDelta(10f, 0f), 0f)
        assertEquals(0f, GestureMapping.viewToImageDelta(Float.POSITIVE_INFINITY, 2f), 0f)
    }

    @Test fun viewTravelBecomesImageTravelAtTheCurrentZoom() {
        assertEquals(15f, GestureMapping.viewToImageDelta(30f, 2f), 1e-5f)   // photo shown at 2 view px per image px
        assertEquals(300f, GestureMapping.viewToImageDelta(30f, 0.1f), 1e-3f) // 4000 px photo on a phone
    }

    @Test fun touchSlopSeparatesATapFromADrag() {
        assertFalse(GestureMapping.passedSlop(0f, 0f, 3f, 4f, 5f))   // exactly 5: still a tap
        assertTrue(GestureMapping.passedSlop(0f, 0f, 3f, 4f, 4.9f))
        assertFalse(GestureMapping.passedSlop(10f, 10f, 10f, 10f, 0f))
    }

    // ---- absolute edits: nothing accumulates, nothing records a non-change -------------------------

    @Test fun dragFollowsTheFingerAfterTheMaskWasPushedAgainstThePhotoEdge() {
        // The finger first goes far beyond the allowed range (the mask is clamped at the edge) ...
        val clamped = MaskEditor.translate(base, id, EditTarget.SHAPE, 1e5f, 0f)!!
        assertTrue(clamped.leftEye.iris.center.x > base.leftEye.iris.center.x)
        // ... and comes back to +15 px. Measured from the SAME base the mask must be exactly at +15,
        // not wherever the clamped intermediate frame left it.
        val back = MaskEditor.translate(base, id, EditTarget.SHAPE, 15f, 0f)!!
        assertEquals(base.leftEye.iris.center.x + 15f, back.leftEye.iris.center.x, 1e-3f)
        assertEquals(base.leftEye.iris.center.y, back.leftEye.iris.center.y, 1e-3f)
    }

    @Test fun editsThatChangeNothingAreNotEdits() {
        assertSame(base, MaskEditor.translate(base, id, EditTarget.SHAPE, 0f, 0f))
        assertSame(base, MaskEditor.translate(base, RegionId.NOSE_BRIDGE, EditTarget.SHAPE, 0f, 0f))
        assertSame(base, MaskEditor.scale(base, id, EditTarget.SHAPE, 1f, 1f))
        assertSame(base, MaskEditor.scale(base, RegionId.LEFT_BROW, EditTarget.SHAPE, 1f, 1f))
        val p = base.outline(id).points[3].p
        assertSame(base, MaskEditor.movePoint(base, id, 3, p))
        assertFalse(base.leftEye.edited)
    }

    @Test fun scaleStaysFiniteAndInsideThePhotoOrIsRejected() {
        for (f in listOf(GestureMapping.MIN_FACTOR, 0.5f, 2f, GestureMapping.MAX_FACTOR)) {
            val r = MaskEditor.scale(base, RegionId.RIGHT_BROW, EditTarget.SHAPE, f, f) ?: continue // rejection is allowed
            for (sp in r.outline(RegionId.RIGHT_BROW).points) {
                assertTrue(sp.p.x in 0f..base.imageWidth.toFloat() && sp.p.y in 0f..base.imageHeight.toFloat())
            }
        }
    }

    // ---- history -----------------------------------------------------------------------------------

    @Test fun oneGestureIsExactlyOneUndoStep() {
        var h = MaskHistory(base)
        for (i in 1..5) h = h.live(MaskEditor.translate(base, id, EditTarget.SHAPE, i * 3f, 0f)!!)
        assertFalse("no step while the finger is still down", h.canUndo)
        h = h.commit(base)
        assertEquals(1, h.past.size)
        val moved = h.present
        assertEquals(base.leftEye.iris.center.x + 15f, moved.leftEye.iris.center.x, 1e-3f)

        h = h.undo()
        assertEquals(base, h.present)
        assertFalse(h.canUndo); assertTrue(h.canRedo)
        h = h.redo()
        assertEquals(moved, h.present)
        assertTrue(h.canUndo); assertFalse(h.canRedo)
    }

    @Test fun aGestureThatEndsWhereItStartedLeavesNoStep() {
        var h = MaskHistory(base)
        h = h.live(MaskEditor.translate(base, id, EditTarget.SHAPE, 25f, 5f)!!)
        h = h.live(base) // finger came back to the start
        val closed = h.commit(base)
        assertSame(h, closed)
        assertFalse(closed.canUndo)
    }

    @Test fun anEditAfterUndoDropsTheRedoBranch() {
        var h = MaskHistory(base).push(MaskEditor.translate(base, id, EditTarget.SHAPE, 10f, 0f)!!)
        h = h.undo()
        assertTrue(h.canRedo)
        h = h.live(MaskEditor.scale(base, RegionId.LEFT_BROW, EditTarget.SHAPE, 1.1f, 1.1f)!!).commit(base)
        assertFalse(h.canRedo)
        assertEquals(1, h.past.size)
    }

    @Test fun historyKeepsTheNewestHundredStepsAndForgetsTheOldest() {
        var h = MaskHistory(base)
        val sets = ArrayList<MaskSet>()
        sets += base
        for (i in 1..105) {
            val s = MaskEditor.translate(base, id, EditTarget.SHAPE, i.toFloat(), 0f)!!
            sets += s
            h = h.push(s)
        }
        assertEquals(MaskHistory.LIMIT, h.past.size)
        var steps = 0
        while (h.canUndo) { h = h.undo(); steps++ }
        assertEquals(MaskHistory.LIMIT, steps)
        assertEquals("the oldest 5 states are gone", sets[5], h.present)
        assertNotEquals(sets[0], h.present)
    }

    @Test fun aLongMixedSessionUndoesAllTheWayBackAndRedoesAllTheWayForward() {
        var h = MaskHistory(base)
        fun step(next: MaskSet?) { h = h.push(next ?: error("edit was rejected")) }

        step(MaskEditor.translate(h.present, id, EditTarget.SHAPE, 12f, -4f))
        step(MaskEditor.scale(h.present, id, EditTarget.SHAPE, 1.1f, 0.95f))
        step(MaskEditor.translate(h.present, id, EditTarget.IRIS, 2f, 1f))
        step(MaskEditor.scale(h.present, id, EditTarget.PUPIL, 1.2f, 1.2f))
        step(MaskEditor.scale(h.present, RegionId.RIGHT_BROW, EditTarget.SHAPE, 1.05f, 1.1f))
        step(MaskEditor.translate(h.present, RegionId.LEFT_BROW, EditTarget.SHAPE, -6f, 3f))
        val bridgePoint = h.present.outline(RegionId.NOSE_BRIDGE).points[3].p
        step(MaskEditor.movePoint(h.present, RegionId.NOSE_BRIDGE, 3, com.vyra.eyetransfer.domain.masks.Pt(bridgePoint.x + 4f, bridgePoint.y + 6f), softRadius = 2))
        step(MaskEditor.insertPointAfter(h.present, RegionId.NOSE_BRIDGE, 1))
        step(MaskEditor.removePoint(h.present, RegionId.NOSE_BRIDGE, 1))
        step(MaskEditor.withParams(h.present, id, EyeLayerParams(0.2f, 0.6f, 2f)))
        step(MaskEditor.resetRegion(h.present, RegionId.LEFT_BROW, base))

        val last = h.present
        val steps = h.past.size
        assertTrue(steps >= 10)
        while (h.canUndo) h = h.undo()
        assertEquals("undo reaches the untouched masks exactly", base, h.present)
        while (h.canRedo) h = h.redo()
        assertEquals("redo reaches the last state exactly", last, h.present)
        assertEquals(steps, h.past.size)
    }

    @Test fun undoDoesNotLeakStateBetweenRegions() {
        var h = MaskHistory(base)
        h = h.push(MaskEditor.translate(h.present, RegionId.LEFT_EYE, EditTarget.SHAPE, 9f, 0f)!!)
        h = h.push(MaskEditor.translate(h.present, RegionId.RIGHT_EYE, EditTarget.SHAPE, -9f, 0f)!!)
        h = h.undo()
        assertEquals(base.rightEye, h.present.rightEye)       // right eye step undone
        assertNotEquals(base.leftEye, h.present.leftEye)      // left eye step kept
        h = h.undo()
        assertEquals(base, h.present)
    }

    @Test fun movingAnEyeKeepsItsOutlineValidAndInsideThePhoto() {
        val r = MaskEditor.translate(base, id, EditTarget.SHAPE, -1e5f, -1e5f)!!
        val b = Geometry.bounds(Geometry.sampleClosed(r.outline(id).points))
        assertTrue(b.left >= -0.01f && b.top >= -0.01f)
        assertTrue(Geometry.isSimple(Geometry.sampleClosed(r.outline(id).points)))
    }
}
