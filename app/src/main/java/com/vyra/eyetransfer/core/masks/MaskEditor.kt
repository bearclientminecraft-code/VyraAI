package com.vyra.eyetransfer.core.masks

import com.vyra.eyetransfer.domain.masks.Pt
import com.vyra.eyetransfer.domain.masks.Circle
import com.vyra.eyetransfer.domain.masks.ClosedShape
import com.vyra.eyetransfer.domain.masks.EditTarget
import com.vyra.eyetransfer.domain.masks.EyeLayerParams
import com.vyra.eyetransfer.domain.masks.EyeMask
import com.vyra.eyetransfer.domain.masks.MaskSet
import com.vyra.eyetransfer.domain.masks.PupilSource
import com.vyra.eyetransfer.domain.masks.RegionId
import com.vyra.eyetransfer.domain.masks.RegionKind
import com.vyra.eyetransfer.domain.masks.ShapePoint
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Manual correction of masks (pure functions, nothing mutates). Every function returns the new
 * [MaskSet], or null when the edit is rejected, so the caller keeps the previous state:
 *  - a point would leave the picture (moves are clamped to the picture, never wrapped),
 *  - the outline would cross itself or collapse below [MIN_AREA_PX],
 *  - an iris/pupil radius would drop below [MIN_RADIUS_PX].
 */
object MaskEditor {
    const val MIN_AREA_PX = 16f
    const val MIN_RADIUS_PX = 1.5f
    /** A shape keeps at least this many control points. */
    const val MIN_CONTROL_POINTS = 5
    const val MAX_CONTROL_POINTS = 64

    /** Moves the whole region (eye: opening + iris + pupil) / only the iris with its pupil / only the pupil. */
    fun translate(set: MaskSet, id: RegionId, target: EditTarget, dx: Float, dy: Float): MaskSet? {
        if (!dx.isFinite() || !dy.isFinite()) return null
        if (id.kind == RegionKind.EYE) {
            val eye = set.eye(id)
            val (cdx, cdy) = when (target) {
                EditTarget.SHAPE -> clampDelta(extent(eye), dx, dy, set)
                EditTarget.IRIS -> clampDelta(circleRect(eye.iris), dx, dy, set)
                EditTarget.PUPIL -> clampDelta(circleRect(eye.pupil), dx, dy, set)
            }
            if (cdx == 0f && cdy == 0f) return set
            val moved = when (target) {
                EditTarget.SHAPE -> eye.copy(
                    opening = shift(eye.opening, cdx, cdy), iris = shift(eye.iris, cdx, cdy), pupil = shift(eye.pupil, cdx, cdy)
                )
                EditTarget.IRIS -> eye.copy(iris = shift(eye.iris, cdx, cdy), pupil = shift(eye.pupil, cdx, cdy))
                EditTarget.PUPIL -> eye.copy(pupil = shift(eye.pupil, cdx, cdy), pupilSource = PupilSource.MANUAL)
            }
            return acceptEye(set, moved.copy(edited = true))
        }
        val m = set.shapeMask(id)
        val rect = Geometry.bounds(Geometry.sampleClosed(m.shape.points))
        val (cdx, cdy) = clampDelta(rect.left, rect.top, rect.right, rect.bottom, dx, dy, set)
        if (cdx == 0f && cdy == 0f) return set
        return acceptShape(set, m.copy(shape = shift(m.shape, cdx, cdy), edited = true))
    }

    /**
     * Scales about the centroid of the outline (SHAPE) or about the circle centre (IRIS/PUPIL).
     * For an eye SHAPE edit the iris and pupil keep their relative position; their radii follow
     * sqrt(sx * sy), so a pure width change does not turn the iris into an ellipse.
     */
    fun scale(set: MaskSet, id: RegionId, target: EditTarget, sx: Float, sy: Float): MaskSet? {
        if (!(sx > 0f && sy > 0f && sx.isFinite() && sy.isFinite())) return null
        if (sx == 1f && sy == 1f) return set // nothing to do: not an edit, and no rounding noise from c + (p - c)
        if (id.kind == RegionKind.EYE) {
            val eye = set.eye(id)
            val scaled = when (target) {
                EditTarget.SHAPE -> {
                    val c = Geometry.centroid(Geometry.sampleClosed(eye.opening.points))
                    val k = sqrt(sx * sy)
                    eye.copy(
                        opening = scaleShape(eye.opening, c, sx, sy),
                        iris = Circle(scalePoint(eye.iris.center, c, sx, sy), eye.iris.radius * k),
                        pupil = Circle(scalePoint(eye.pupil.center, c, sx, sy), eye.pupil.radius * k)
                    )
                }
                EditTarget.IRIS -> eye.copy(iris = eye.iris.copy(radius = eye.iris.radius * sqrt(sx * sy)))
                EditTarget.PUPIL -> eye.copy(
                    pupil = eye.pupil.copy(radius = eye.pupil.radius * sqrt(sx * sy)), pupilSource = PupilSource.MANUAL
                )
            }
            return acceptEye(set, scaled.copy(edited = true))
        }
        val m = set.shapeMask(id)
        val c = Geometry.centroid(Geometry.sampleClosed(m.shape.points))
        return acceptShape(set, m.copy(shape = scaleShape(m.shape, c, sx, sy), edited = true))
    }

    /**
     * Drags control point [index] to [to] (clamped into the picture). With [softRadius] > 0 the
     * neighbours along the outline follow with a smooth falloff; sharp points never follow.
     */
    fun movePoint(set: MaskSet, id: RegionId, index: Int, to: Pt, softRadius: Int = 0): MaskSet? {
        val shape = set.outline(id)
        if (index !in shape.points.indices || !Geometry.isFinite(to)) return null
        val n = shape.points.size
        val target = Pt(to.x.coerceIn(0f, set.imageWidth.toFloat()), to.y.coerceIn(0f, set.imageHeight.toFloat()))
        val dx = target.x - shape.points[index].p.x
        val dy = target.y - shape.points[index].p.y
        if (dx == 0f && dy == 0f) return set // the point is already there: not an edit
        val moved = shape.points.mapIndexed { i, sp ->
            val k = min(abs(i - index), n - abs(i - index))
            val w = when {
                k == 0 -> 1f
                sp.sharp || softRadius <= 0 || k > softRadius -> 0f
                else -> 0.5f * (1f + cos(PI.toFloat() * k / (softRadius + 1)))
            }
            if (w == 0f) sp else ShapePoint(
                Pt(
                    (sp.p.x + dx * w).coerceIn(0f, set.imageWidth.toFloat()),
                    (sp.p.y + dy * w).coerceIn(0f, set.imageHeight.toFloat())
                ),
                sp.sharp
            )
        }
        return replaceOutline(set, id, ClosedShape(moved))
    }

    /** Inserts a smooth point halfway along the curve between control point [index] and the next one. */
    fun insertPointAfter(set: MaskSet, id: RegionId, index: Int): MaskSet? {
        val shape = set.outline(id)
        if (index !in shape.points.indices || shape.points.size >= MAX_CONTROL_POINTS) return null
        val mid = Geometry.segmentPoint(shape.points, index, 0.5f)
        val pts = shape.points.toMutableList()
        pts.add(index + 1, ShapePoint(mid, sharp = false))
        return replaceOutline(set, id, ClosedShape(pts))
    }

    /** Removes control point [index]. Sharp points (eye corners, brow ends) cannot be removed. */
    fun removePoint(set: MaskSet, id: RegionId, index: Int): MaskSet? {
        val shape = set.outline(id)
        if (index !in shape.points.indices || shape.points.size <= MIN_CONTROL_POINTS) return null
        if (shape.points[index].sharp) return null
        val pts = shape.points.toMutableList()
        pts.removeAt(index)
        return replaceOutline(set, id, ClosedShape(pts))
    }

    fun withParams(set: MaskSet, id: RegionId, params: EyeLayerParams): MaskSet? {
        if (id.kind != RegionKind.EYE) return null
        val p = EyeLayerParams(
            lidBandRatio = params.lidBandRatio.coerceIn(EyeLayerParams.MIN_LID_BAND, EyeLayerParams.MAX_LID_BAND),
            surroundRatio = params.surroundRatio.coerceIn(EyeLayerParams.MIN_SURROUND, EyeLayerParams.MAX_SURROUND),
            edgeSoftnessPx = params.edgeSoftnessPx.coerceIn(EyeLayerParams.MIN_SOFTNESS, EyeLayerParams.MAX_SOFTNESS)
        )
        val eye = set.eye(id)
        return set.withEye(eye.copy(params = p, edited = true))
    }

    /** Puts region [id] back to what [detected] holds for it; the other regions are kept. */
    fun resetRegion(set: MaskSet, id: RegionId, detected: MaskSet): MaskSet =
        if (id.kind == RegionKind.EYE) set.withEye(detected.eye(id).copy(edited = false))
        else set.withShapeMask(detected.shapeMask(id).copy(edited = false))

    // ---- validation ---------------------------------------------------------------------------

    private fun replaceOutline(set: MaskSet, id: RegionId, shape: ClosedShape): MaskSet? =
        if (id.kind == RegionKind.EYE) acceptEye(set, set.eye(id).copy(opening = shape, edited = true))
        else acceptShape(set, set.shapeMask(id).copy(shape = shape, edited = true))

    private fun acceptShape(set: MaskSet, m: com.vyra.eyetransfer.domain.masks.ShapeMask): MaskSet? =
        if (shapeOk(m.shape, set)) set.withShapeMask(m) else null

    private fun acceptEye(set: MaskSet, e: EyeMask): MaskSet? {
        if (!shapeOk(e.opening, set)) return null
        for (c in listOf(e.iris, e.pupil)) {
            if (!(c.radius >= MIN_RADIUS_PX) || !Geometry.isFinite(c.center)) return null
            if (c.center.x < 0f || c.center.y < 0f || c.center.x > set.imageWidth || c.center.y > set.imageHeight) return null
        }
        return set.withEye(e)
    }

    private fun shapeOk(shape: ClosedShape, set: MaskSet): Boolean {
        if (shape.points.any { !Geometry.isFinite(it.p) }) return false
        if (shape.points.any { it.p.x < 0f || it.p.y < 0f || it.p.x > set.imageWidth || it.p.y > set.imageHeight }) return false
        val poly = Geometry.sampleClosed(shape.points)
        return Geometry.area(poly) >= MIN_AREA_PX && Geometry.isSimple(poly)
    }

    // ---- small helpers ------------------------------------------------------------------------

    private fun shift(s: ClosedShape, dx: Float, dy: Float) =
        ClosedShape(s.points.map { ShapePoint(Pt(it.p.x + dx, it.p.y + dy), it.sharp) })

    private fun shift(c: Circle, dx: Float, dy: Float) = Circle(Pt(c.center.x + dx, c.center.y + dy), c.radius)

    private fun scalePoint(p: Pt, c: Pt, sx: Float, sy: Float) =
        Pt(c.x + (p.x - c.x) * sx, c.y + (p.y - c.y) * sy)

    private fun scaleShape(s: ClosedShape, c: Pt, sx: Float, sy: Float) =
        ClosedShape(s.points.map { ShapePoint(scalePoint(it.p, c, sx, sy), it.sharp) })

    private class Box(val l: Float, val t: Float, val r: Float, val b: Float)

    private fun circleRect(c: Circle) = Box(c.center.x - c.radius, c.center.y - c.radius, c.center.x + c.radius, c.center.y + c.radius)

    private fun extent(e: EyeMask): Box {
        val b = Geometry.bounds(Geometry.sampleClosed(e.opening.points))
        val i = circleRect(e.iris)
        return Box(minOf(b.left, i.l), minOf(b.top, i.t), maxOf(b.right, i.r), maxOf(b.bottom, i.b))
    }

    private fun clampDelta(b: Box, dx: Float, dy: Float, set: MaskSet) = clampDelta(b.l, b.t, b.r, b.b, dx, dy, set)

    /** Limits a move so that the box [l,t,r,b] stays inside the picture. */
    private fun clampDelta(l: Float, t: Float, r: Float, b: Float, dx: Float, dy: Float, set: MaskSet): Pair<Float, Float> {
        val loX = -l
        val hiX = set.imageWidth - r
        val loY = -t
        val hiY = set.imageHeight - b
        val cdx = if (loX > hiX) 0f else dx.coerceIn(loX, hiX)
        val cdy = if (loY > hiY) 0f else dy.coerceIn(loY, hiY)
        return cdx to cdy
    }
}

/** Undo/redo over immutable snapshots (a [MaskSet] is a few hundred numbers, so snapshots are cheap). */
data class MaskHistory(
    val present: MaskSet,
    val past: List<MaskSet> = emptyList(),
    val future: List<MaskSet> = emptyList()
) {
    val canUndo: Boolean get() = past.isNotEmpty()
    val canRedo: Boolean get() = future.isNotEmpty()

    /** Replaces the present set while a gesture is running: no history step yet (see [commit]). */
    fun live(next: MaskSet): MaskHistory = copy(present = next)

    /**
     * Closes a gesture that started from [base]: ONE history step for the whole gesture, the redo
     * branch is dropped. A gesture that ended where it began (or was rejected throughout) adds nothing.
     */
    fun commit(base: MaskSet, limit: Int = LIMIT): MaskHistory =
        if (present == base) this else MaskHistory(present, (past + base).takeLast(limit), emptyList())

    /** Records [next] as a new step (drops the redo branch). No-op when nothing changed. */
    fun push(next: MaskSet, limit: Int = LIMIT): MaskHistory =
        if (next == present) this else MaskHistory(next, (past + present).takeLast(limit), emptyList())

    fun undo(): MaskHistory = if (past.isEmpty()) this else MaskHistory(past.last(), past.dropLast(1), listOf(present) + future)

    fun redo(): MaskHistory = if (future.isEmpty()) this else MaskHistory(future.first(), past + present, future.drop(1))

    companion object {
        const val LIMIT = 100
    }
}
