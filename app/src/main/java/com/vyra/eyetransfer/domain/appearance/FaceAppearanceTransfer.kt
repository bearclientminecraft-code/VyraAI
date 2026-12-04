package com.vyra.eyetransfer.domain.appearance

import com.vyra.eyetransfer.domain.analysis.EyeSide
import com.vyra.eyetransfer.domain.analysis.HeadPose
import com.vyra.eyetransfer.domain.eyeanalysis.FaceFrame
import com.vyra.eyetransfer.domain.transfer.EyeGeometryPx
import com.vyra.eyetransfer.domain.transfer.FaceGeometryPx
import com.vyra.eyetransfer.domain.transfer.PixelPatch
import com.vyra.eyetransfer.domain.transfer.PixelRect
import com.vyra.eyetransfer.domain.transfer.Vec2
import kotlin.math.max

/** Read/write access to rectangles of an image (a Bitmap on Android, an IntArray frame in video/tests). */
interface PixelSurface {
    val width: Int
    val height: Int
    fun read(r: PixelRect): PixelPatch
    fun write(p: PixelPatch)
}

class IntArraySurface(val argb: IntArray, override val width: Int, override val height: Int) : PixelSurface {
    override fun read(r: PixelRect): PixelPatch {
        val px = IntArray(r.width * r.height)
        for (j in 0 until r.height) System.arraycopy(argb, (r.top + j) * width + r.left, px, j * r.width, r.width)
        return PixelPatch(r, px)
    }

    override fun write(p: PixelPatch) {
        val r = p.rect
        for (j in 0 until r.height) System.arraycopy(p.pixels, j * r.width, argb, (r.top + j) * width + r.left, r.width)
    }
}

/**
 * Reference Photo prepared ONCE for Photo and Video transfer: geometry + pose (for the shape
 * composer) and, per side, the eye appearance (plate, iris texture, mesh) and the brow appearance
 * (hair matte, hair colour, mesh). Only small regions of the Reference are kept in memory.
 */
class ReferenceAppearance(
    val geometry: FaceGeometryPx,
    val pose: HeadPose?,
    val eyes: Map<EyeSide, ReferenceEyeAppearance>,
    val brows: Map<EyeSide, ReferenceBrowAppearance>
) {
    companion object {
        fun build(surface: PixelSurface, geometry: FaceGeometryPx, pose: HeadPose?): ReferenceAppearance? {
            val eyes = HashMap<EyeSide, ReferenceEyeAppearance>()
            val brows = HashMap<EyeSide, ReferenceBrowAppearance>()
            for (side in EyeSide.entries) {
                val eye = geometry.eye(side)
                val rect = ReferenceEyeAppearance.requiredRect(eye, eye.browPoints, surface.width, surface.height) ?: return null
                if (rect.isEmpty) return null
                eyes[side] = ReferenceEyeAppearance.build(surface.read(rect), eye, eye.browPoints) ?: return null
                BrowGeometry.of(eye)?.let { b ->
                    val br = ReferenceBrowAppearance.requiredRect(b, surface.width, surface.height)
                    if (!br.isEmpty) brows[side] = ReferenceBrowAppearance.build(surface.read(br), b)
                }
            }
            return ReferenceAppearance(geometry, pose, eyes, brows)
        }
    }
}

data class AppearanceReport(val eyes: List<EyeAppearanceReport>, val brows: List<BrowReport>, val newBrows: Map<EyeSide, BrowGeometry>, val finalEyes: Map<EyeSide, EyeGeometryPx>)

/**
 * Full Eye & Eyebrow Appearance Transfer on one image or video frame:
 * 1. Target brows segmented on the ORIGINAL pixels (both sides, before anything is written);
 * 2. eyes: anatomical mesh transfer of the Reference lids/lashes/sclera + independent iris, relit;
 * 3. brows: old brow removed, skin rebuilt, Reference hair drawn on the adapted brow geometry.
 * Stateful only for video (colour field and brow mask margin smoothing); call [reset] on a cut.
 */
class FaceAppearanceRenderer(val reference: ReferenceAppearance) {
    private val eyeRenderers = EyeSide.entries.associateWith { EyeAppearanceRenderer() }
    private val browRenderers = EyeSide.entries.associateWith { BrowRenderer() }

    fun reset() { eyeRenderers.values.forEach { it.reset() }; browRenderers.values.forEach { it.reset() } }

    /** Composed eye + per-side manual adjustments and moved control points. */
    fun finalEye(composed: EyeGeometryPx, settings: AppearanceSettings): EyeGeometryPx {
        val s = composed.side
        return SideEyeEditor.apply(composed, settings.eye(s), settings.offsets(s, ControlGroup.UPPER_LID), settings.offsets(s, ControlGroup.LOWER_LID))
    }

    /** Where the Reference brow goes on this Target (null when the brow landmarks are unusable). */
    fun newBrow(side: EyeSide, target: FaceGeometryPx, targetPose: HeadPose?, settings: AppearanceSettings, minCos: Double = FaceFrame.MIN_COS): BrowGeometry? {
        val refBrow = reference.brows[side]?.geometry ?: return null
        val tBrow = BrowGeometry.of(target.eye(side)) ?: return null
        val tf = FaceFrame.of(target, targetPose, minCos) ?: return null
        val rf = FaceFrame.of(reference.geometry, reference.pose) ?: return null
        val tIod = iod(target, tf); val rIod = iod(reference.geometry, rf)
        if (!(tIod > 0) || !(rIod > 0)) return null
        val placed = BrowShapeAdapter.place(refBrow, reference.geometry.eye(side), rf, rIod, tBrow, target.eye(side), tf, tIod, settings.brow)
        val ew = target.eye(side).width
        val ou = settings.offsets(side, ControlGroup.BROW_UPPER); val ol = settings.offsets(side, ControlGroup.BROW_LOWER)
        if (ou.isEmpty() && ol.isEmpty()) return placed
        fun mv(l: List<Vec2>, o: Map<Int, PointOffset>) = l.mapIndexed { i, p -> o[i]?.let { p + Vec2(it.dx * ew, it.dy * ew) } ?: p }
        return BrowGeometry(side, mv(placed.upper, ou), mv(placed.lower, ol))
    }

    fun render(
        surface: PixelSurface,
        target: FaceGeometryPx,
        targetPose: HeadPose?,
        composedEyes: Map<EyeSide, EyeGeometryPx>,
        weights: Map<EyeSide, Double>,
        settings: AppearanceSettings,
        occlusion: ((Double, Double) -> Double)? = null,
        temporal: Double = 0.0,
        minCos: Double = FaceFrame.MIN_COS
    ): AppearanceReport {
        val w = surface.width; val h = surface.height
        val tf = FaceFrame.of(target, targetPose, minCos)
        val up = tf?.yAxis ?: Vec2(0.0, -1.0)
        val strength = settings.strength.toDouble().coerceIn(0.0, 1.0)
        val el = settings.elements
        val browPlans = HashMap<EyeSide, BrowPlan>()
        val newBrows = HashMap<EyeSide, BrowGeometry>()
        // 1. Brow segmentation on the original pixels.
        for (side in EyeSide.entries) {
            val weight = (weights[side] ?: 0.0) * strength
            if (weight <= 0.0 || !(el.brows || el.removeTargetBrows)) continue
            val tBrow = BrowGeometry.of(target.eye(side)) ?: continue
            val nb = if (el.brows) newBrow(side, target, targetPose, settings, minCos) else null
            nb?.let { newBrows[side] = it }
            val r = browRenderers.getValue(side)
            val te = target.eye(side)
            val plan = r.plan(tBrow, nb, up, w, h, r.margin ?: (0.4 * tBrow.thickness + 2), EyeAnatomy.openingContour(te), te.width)
            if (plan.rect.isEmpty) continue
            r.prepare(plan, surface.read(plan.rect), temporal)
            browPlans[side] = plan
        }
        // 2. Eyes.
        val eyeReports = ArrayList<EyeAppearanceReport>()
        val finals = HashMap<EyeSide, EyeGeometryPx>()
        if (el.eyelids || el.lashes || el.sclera || el.iris) for (side in EyeSide.entries) {
            val weight = (weights[side] ?: 0.0) * strength
            val composed = composedEyes[side] ?: continue
            val ref = reference.eyes[side] ?: continue
            if (weight <= 0.0) { eyeRenderers.getValue(side).reset(); continue }
            val fin = finalEye(composed, settings)
            finals[side] = fin
            val clamp = target.eye(side).browPoints + (newBrows[side]?.polygon ?: emptyList())
            val r = eyeRenderers.getValue(side)
            val plan = r.plan(fin, clamp, w, h) ?: continue
            val patch = surface.read(plan.rect)
            eyeReports += r.render(plan, patch, ref, el, settings.pupilSizePercent, weight, occlusion, temporal)
            surface.write(patch)
        }
        // 3. Brows.
        val browReports = ArrayList<BrowReport>()
        for ((side, plan) in browPlans) {
            val weight = (weights[side] ?: 0.0) * strength
            val patch = surface.read(plan.rect)
            browReports += browRenderers.getValue(side).render(plan, patch, reference.brows[side], el, settings.brow, weight, occlusion)
            surface.write(patch)
        }
        return AppearanceReport(eyeReports, browReports, newBrows, finals)
    }

    companion object {
        fun iod(g: FaceGeometryPx, f: FaceFrame) = f.toFace(g.leftEye.irisCenter).distanceTo(f.toFace(g.rightEye.irisCenter))

        /** Reference geometry rescaled to another resolution of the same photo. */
        fun scaled(g: FaceGeometryPx, w: Int, h: Int): FaceGeometryPx {
            val sx = w.toDouble() / g.width; val sy = h.toDouble() / g.height
            fun s(p: Vec2) = Vec2(p.x * sx, p.y * sy)
            fun e(x: EyeGeometryPx) = EyeGeometryPx(x.side, x.upperLid.map(::s), x.lowerLid.map(::s), s(x.irisCenter), x.irisRadius * max(sx, sy), x.browPoints.map(::s))
            return FaceGeometryPx(w, h, e(g.leftEye), e(g.rightEye))
        }
    }
}
