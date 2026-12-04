package com.vyra.eyetransfer.domain.appearance

import com.vyra.eyetransfer.domain.analysis.EyeSide
import com.vyra.eyetransfer.domain.transfer.EyeGeometryPx
import com.vyra.eyetransfer.domain.transfer.PixelPatch
import com.vyra.eyetransfer.domain.transfer.PixelRect
import com.vyra.eyetransfer.domain.transfer.Vec2
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Iris (with pupil and limbus) of the Reference unrolled into polar coordinates of its own eye frame:
 * [NA] angles x [NR] radii up to [R_MAX] iris radii. Parts hidden by the Reference lids are
 * RECONSTRUCTED by copying the visible texture of the same ring shifted by the hidden arc (radial
 * fibres stay radial) instead of being stretched, so the iris can be moved, resized and shown more
 * open than in the Reference.
 */
class IrisTexture(val r: FloatArray, val g: FloatArray, val b: FloatArray, val pupilRatio: Double, val visibleFraction: Double) {
    /** [rn] radius / iris radius, [angle] radians in the eye frame. */
    fun sample(rn: Double, angle: Double, out: FloatArray) {
        val fa = ((angle / (2 * Math.PI)) * NA).let { it - floor(it / NA) * NA }
        val fr = (rn / R_MAX * NR - 0.5).coerceIn(0.0, NR - 1.0)
        val a0 = floor(fa).toInt() % NA; val a1 = (a0 + 1) % NA; val ta = (fa - floor(fa)).toFloat()
        val r0 = floor(fr).toInt(); val r1 = min(NR - 1, r0 + 1); val tr = (fr - r0).toFloat()
        fun v(p: FloatArray): Float {
            val x0 = p[r0 * NA + a0] * (1 - ta) + p[r0 * NA + a1] * ta
            val x1 = p[r1 * NA + a0] * (1 - ta) + p[r1 * NA + a1] * ta
            return x0 * (1 - tr) + x1 * tr
        }
        out[0] = v(r); out[1] = v(g); out[2] = v(b)
    }

    companion object {
        const val NA = 128
        const val NR = 28
        const val R_MAX = 1.08
        const val DEFAULT_PUPIL = 0.36

        fun extract(patch: PixelPatch, eye: EyeGeometryPx, opening: List<Vec2>): IrisTexture {
            val f = eye.frame!!
            val n = NA * NR
            val ch = Array(3) { FloatArray(n) }
            val valid = BooleanArray(n)
            val rgb = FloatArray(3)
            val c = eye.irisCenter; val rad = eye.irisRadius
            for (ri in 0 until NR) {
                val rn = (ri + 0.5) / NR * R_MAX
                for (ai in 0 until NA) {
                    val a = ai * 2 * Math.PI / NA
                    val d = f.u * (cos(a) * rn * rad) + f.v * (sin(a) * rn * rad)
                    val p = c + d
                    if (Shapes.signedDistance(opening, p.x, p.y) > -1.0) continue
                    if (!patch.sample(p.x, p.y, rgb)) continue
                    val k = ri * NA + ai
                    valid[k] = true
                    for (q in 0..2) ch[q][k] = rgb[q]
                }
            }
            val visible = valid.count { it }.toDouble() / n
            // Pupil: first radius where the ring luminance rises half-way from the centre to the iris median.
            val lum = DoubleArray(NR) { Double.NaN }
            for (ri in 0 until NR) {
                var s = 0.0; var m = 0
                for (ai in 0 until NA) { val k = ri * NA + ai; if (valid[k]) { s += 0.299 * ch[0][k] + 0.587 * ch[1][k] + 0.114 * ch[2][k]; m++ } }
                if (m >= 3) lum[ri] = s / m
            }
            val inner = lum.take(NR / 5).filter { !it.isNaN() }.minOrNull()
            val irisRings = lum.slice(NR * 2 / 5 until NR * 4 / 5).filter { !it.isNaN() }.sorted()
            var pupil = DEFAULT_PUPIL
            if (inner != null && irisRings.isNotEmpty()) {
                val med = irisRings[irisRings.size / 2]
                if (med - inner > 12) {
                    val thr = (inner + med) / 2
                    val idx = (0 until NR).firstOrNull { !lum[it].isNaN() && lum[it] >= thr && it > 0 }
                    if (idx != null) pupil = ((idx.toDouble()) / NR * R_MAX).coerceIn(0.15, 0.65)
                }
            }
            fillRings(ch, valid)
            return IrisTexture(ch[0], ch[1], ch[2], pupil, visible)
        }

        /** Fills hidden arcs of every ring from the visible arc of the same ring (shifted copy). */
        private fun fillRings(ch: Array<FloatArray>, valid: BooleanArray) {
            val ringValid = BooleanArray(NR)
            for (ri in 0 until NR) {
                val base = ri * NA
                val cnt = (0 until NA).count { valid[base + it] }
                if (cnt == 0) continue
                ringValid[ri] = true
                if (cnt == NA) continue
                val filled = valid.copyOfRange(base, base + NA)
                var guard = 0
                while (filled.any { !it } && guard++ < 8) {
                    // Each pass copies from the nearest valid run, shifted by the length of the gap.
                    val start = (0 until NA).first { filled[it] && !filled[(it + 1) % NA] }
                    var len = 0
                    while (!filled[(start + 1 + len) % NA] && len < NA) len++
                    val avail = cnt
                    for (j in 0 until len) {
                        val dst = (start + 1 + j) % NA
                        var srcIdx = ((start - (len - 1 - j) % max(1, avail)) % NA + NA) % NA
                        var tries = 0
                        while (!filled[srcIdx] && tries++ < NA) srcIdx = (srcIdx - 1 + NA) % NA
                        // Smooth the seam at both ends of the copied arc.
                        for (q in 0..2) ch[q][base + dst] = ch[q][base + srcIdx]
                        filled[dst] = true
                    }
                }
                // Light blur along the ring over the filled samples to hide the seams.
                for (q in 0..2) {
                    val src = ch[q].copyOfRange(base, base + NA)
                    for (ai in 0 until NA) if (!valid[base + ai]) {
                        ch[q][base + ai] = (src[(ai - 1 + NA) % NA] + 2 * src[ai] + src[(ai + 1) % NA]) / 4
                    }
                }
            }
            for (ri in 0 until NR) if (!ringValid[ri]) {
                val near = (0 until NR).filter { ringValid[it] }.minByOrNull { kotlin.math.abs(it - ri) }
                for (q in 0..2) for (ai in 0 until NA) ch[q][ri * NA + ai] = if (near != null) ch[q][near * NA + ai] else if (ri < NR / 3) 30f else 90f
            }
        }
    }
}

/**
 * Everything the transfer needs from one Reference eye, computed ONCE (also for a whole video):
 * anatomy + mesh, the eye-region pixels with the iris removed and the sclera rebuilt under it
 * ("plate", so the iris can be placed anywhere) and the polar iris texture.
 */
class ReferenceEyeAppearance(
    val side: EyeSide,
    val anatomy: EyeAnatomy,
    val plate: PixelPatch,
    val iris: IrisTexture,
    val scleraMean: FloatArray
) {
    companion object {
        /** Region of the Reference photo that has to be read for [eye]. */
        fun requiredRect(eye: EyeGeometryPx, brow: List<Vec2>, w: Int, h: Int): PixelRect? =
            EyeAnatomy.of(eye, brow)?.mesh?.bounds(4.0, w, h)

        fun build(patch: PixelPatch, eye: EyeGeometryPx, brow: List<Vec2>): ReferenceEyeAppearance? {
            val anatomy = EyeAnatomy.of(eye, brow) ?: return null
            val opening = anatomy.opening
            val iris = IrisTexture.extract(patch, eye, opening)
            val f = anatomy.frame
            val rect = patch.rect
            val w = rect.width
            val px = patch.pixels.copyOf()
            val c = eye.irisCenter; val rad = eye.irisRadius
            val clear = rad * 1.14
            // Sclera colour statistics: bright opening pixels outside the iris.
            var sr = 0.0; var sg = 0.0; var sb = 0.0; var m = 0
            val lums = ArrayList<Pair<Double, Int>>()
            for (j in 0 until rect.height) for (i in 0 until w) {
                val x = rect.left + i + 0.5; val y = rect.top + j + 0.5
                if (Vec2(x, y).distanceTo(c) < clear) continue
                if (Shapes.signedDistance(opening, x, y) > -1.0) continue
                val p = px[j * w + i]
                lums += Pair(0.299 * (p ushr 16 and 255) + 0.587 * (p ushr 8 and 255) + 0.114 * (p and 255), p)
            }
            lums.sortBy { it.first }
            for (q in lums.subList(lums.size / 2, lums.size)) { val p = q.second; sr += p ushr 16 and 255; sg += p ushr 8 and 255; sb += p and 255; m++ }
            val scl = if (m > 0) floatArrayOf((sr / m).toFloat(), (sg / m).toFloat(), (sb / m).toFloat()) else floatArrayOf(225f, 220f, 215f)
            val rgbA = FloatArray(3); val rgbB = FloatArray(3)
            for (j in 0 until rect.height) for (i in 0 until w) {
                val x = rect.left + i + 0.5; val y = rect.top + j + 0.5
                val d = Vec2(x, y).distanceTo(c)
                if (d > rad * 1.22) continue
                val sd = Shapes.signedDistance(opening, x, y)
                if (sd > 0.5) continue
                // Rebuild the sclera along the eye axis: interpolate between the sclera just left and right of the iris.
                val l = f.toLocal(Vec2(x, y)); val lc = f.toLocal(c)
                val dy = (l.y - lc.y) * f.width
                val half = if (clear * clear > dy * dy) sqrt(clear * clear - dy * dy) / f.width else 0.0
                val xa = lc.x - half - 1.5 / f.width; val xb = lc.x + half + 1.5 / f.width
                val pa = f.toWorld(Vec2(xa, l.y)); val pb = f.toWorld(Vec2(xb, l.y))
                val okA = Shapes.signedDistance(opening, pa.x, pa.y) < -0.8 && patch.sample(pa.x, pa.y, rgbA)
                val okB = Shapes.signedDistance(opening, pb.x, pb.y) < -0.8 && patch.sample(pb.x, pb.y, rgbB)
                val t = if (xb > xa) ((l.x - xa) / (xb - xa)).coerceIn(0.0, 1.0).toFloat() else 0.5f
                val fill = FloatArray(3) { q ->
                    when {
                        okA && okB -> rgbA[q] * (1 - t) + rgbB[q] * t
                        okA -> rgbA[q] * 0.6f + scl[q] * 0.4f
                        okB -> rgbB[q] * 0.6f + scl[q] * 0.4f
                        else -> scl[q]
                    }
                }
                val a = (1.0 - Shapes.smoothstep(rad * 1.12, rad * 1.22, d)) * (1.0 - Shapes.smoothstep(-0.5, 0.5, sd))
                val k = j * w + i
                val p = px[k]
                val o = intArrayOf(p ushr 16 and 255, p ushr 8 and 255, p and 255)
                val nv = IntArray(3) { q -> (o[q] + (fill[q] - o[q]) * a).roundToInt().coerceIn(0, 255) }
                px[k] = (p and 0xFF000000.toInt()) or (nv[0] shl 16) or (nv[1] shl 8) or nv[2]
            }
            return ReferenceEyeAppearance(eye.side, anatomy, PixelPatch(rect, px), iris, scl)
        }
    }
}

data class EyeAppearanceReport(val side: EyeSide, val changedPixels: Int, val irisPixels: Int, val coveredPixels: Int, val foldovers: Int)

/** Target geometry of one eye for this image/frame, plus the region that has to be read and written. */
class EyeAppearancePlan(val anatomy: EyeAnatomy, val rect: PixelRect)

/**
 * Eye & lid appearance transfer for one eye. Per Target pixel inside the new anatomical mesh:
 * 1. piecewise-affine anatomical map (opening, upper lid band, lower lid band, periocular ring each
 *    by its own landmarks) into the Reference plate — lids, lashes, lid fold and sclera come from the
 *    Reference, placed on the Target's new geometry;
 * 2. iris + pupil drawn independently at the new iris position/size from the polar texture (pupil
 *    ratio adjustable), clipped by the new lids with a soft limbus and an upper-lid shadow;
 * 3. lighting/colour: a harmonic correction field solved on the mesh vertices from the colour
 *    difference on the outer border (Poisson-style seam removal) — full on skin, reduced in the
 *    opening so the Reference iris colour stays; optionally smoothed between video frames;
 * 4. skin grain matched to the Target with noise anchored to the Reference texture (no flicker);
 * 5. per-element alpha (eyelids / lashes / sclera / iris) x border feather x strength x visibility
 *    x (1 - occlusion).
 */
class EyeAppearanceRenderer {
    private var previous: Array<DoubleArray>? = null

    fun reset() { previous = null }

    fun plan(eye: EyeGeometryPx, brow: List<Vec2>, w: Int, h: Int): EyeAppearancePlan? {
        val a = EyeAnatomy.of(eye, brow) ?: return null
        val rect = a.mesh.bounds(2.0, w, h)
        if (rect.isEmpty) return null
        return EyeAppearancePlan(a, rect)
    }

    fun render(
        plan: EyeAppearancePlan,
        target: PixelPatch,
        ref: ReferenceEyeAppearance,
        elements: AppearanceElements,
        pupilPercent: Float,
        alphaScale: Double,
        occlusion: ((Double, Double) -> Double)? = null,
        /** 0 = no temporal smoothing (photo), else EMA factor of the colour field per frame. */
        temporal: Double = 0.0
    ): EyeAppearanceReport {
        require(target.rect == plan.rect)
        val tm = plan.anatomy.mesh
        val rm = ref.anatomy.mesh
        val map = MeshMap.build(tm, rm, plan.rect)
        val rect = plan.rect
        val w = rect.width; val n = w * rect.height
        val corr = correction(plan, target, ref, occlusion, temporal)
        val tf = plan.anatomy.frame
        val opening = plan.anatomy.opening
        val ic = plan.anatomy.irisCenter
        val ir = max(0.5, plan.anatomy.irisRadius)
        val pupilRef = ref.iris.pupilRatio
        val pupilNew = (pupilRef * (1.0 + pupilPercent.coerceIn(AppearanceSettings.PUPIL_RANGE) / 100.0)).coerceIn(0.12, 0.75)
        val grain = grainSigma(map, target, ref)
        val rgb = FloatArray(3); val irgb = FloatArray(3)
        var changed = 0; var irisPx = 0; var covered = 0
        val out = target.pixels.copyOf()
        for (k in 0 until n) {
            if (!map.covered(k)) continue
            covered++
            val x = rect.left + k % w + 0.5; val y = rect.top + k / w + 0.5
            val region = MeshRegion.entries[map.region[k].toInt()]
            val lv = map.level[k].toDouble()
            val feather = 1.0 - Shapes.smoothstep(1.15, 2.0, lv)
            if (feather <= 0.0) continue
            val tp = target.pixels[k]
            val ty = 0.299f * (tp ushr 16 and 255) + 0.587f * (tp ushr 8 and 255) + 0.114f * (tp and 255)
            val tcb = -0.168736f * (tp ushr 16 and 255) - 0.331264f * (tp ushr 8 and 255) + 0.5f * (tp and 255)
            val tcr = 0.5f * (tp ushr 16 and 255) - 0.418688f * (tp ushr 8 and 255) - 0.081312f * (tp and 255)
            val inOpening = region == MeshRegion.OPENING
            val kY = if (inOpening) 0.75 else 1.0
            val kC = if (inOpening) 0.35 else 1.0
            val cY = map.interpolate(tm, corr[0], k); val cCb = map.interpolate(tm, corr[1], k); val cCr = map.interpolate(tm, corr[2], k)
            var by: Double; var bcb: Double; var bcr: Double
            if (!ref.plate.sample(map.sx[k].toDouble(), map.sy[k].toDouble(), rgb)) continue
            by = 0.299 * rgb[0] + 0.587 * rgb[1] + 0.114 * rgb[2] + cY * kY
            bcb = -0.168736 * rgb[0] - 0.331264 * rgb[1] + 0.5 * rgb[2] + cCb * kC
            bcr = 0.5 * rgb[0] - 0.418688 * rgb[1] - 0.081312 * rgb[2] + cCr * kC
            if (!inOpening && grain > 0.0) by += grain * hashNoise(map.sx[k], map.sy[k])
            if (inOpening && !elements.sclera) { by = ty.toDouble(); bcb = tcb.toDouble(); bcr = tcr.toDouble() }
            var irisA = 0.0
            if (elements.iris) {
                val d = Vec2(x, y) - ic
                val dist = d.length()
                if (dist < ir * IrisTexture.R_MAX + 1.0) {
                    val sd = Shapes.signedDistance(opening, x, y)
                    val inside = (0.5 - sd).coerceIn(0.0, 1.0)
                    if (inside > 0.0) {
                        var rn = dist / ir
                        // Pupil size: piecewise-linear radial remap (pupil and iris rings kept separate).
                        rn = if (rn < pupilNew) rn / pupilNew * pupilRef else pupilRef + (rn - pupilNew) / (1.0 - pupilNew) * (1.0 - pupilRef)
                        if (dist / ir > 1.0) rn = dist / ir
                        val ang = atan2(d.dot(tf.v), d.dot(tf.u))
                        ref.iris.sample(rn, ang, irgb)
                        // Shadow of the upper lid on the iris.
                        val up = map.upper[k].toDouble()
                        val shade = 1.0 - 0.22 * Shapes.smoothstep(0.55, 1.0, up) * exp(-max(0.0, -sd) / (0.35 * ir))
                        val iy = (0.299 * irgb[0] + 0.587 * irgb[1] + 0.114 * irgb[2]) * shade + cY * 0.75
                        val icb = -0.168736 * irgb[0] - 0.331264 * irgb[1] + 0.5 * irgb[2] + cCb * 0.35
                        val icr = 0.5 * irgb[0] - 0.418688 * irgb[1] - 0.081312 * irgb[2] + cCr * 0.35
                        irisA = (ir * IrisTexture.R_MAX + 0.5 - dist).coerceIn(0.0, 1.0) * inside
                        by += (iy - by) * irisA; bcb += (icb - bcb) * irisA; bcr += (icr - bcr) * irisA
                        if (irisA > 0.5) irisPx++
                    }
                }
            }
            val elemA = when (region) {
                MeshRegion.OPENING -> if (elements.sclera) 1.0 else irisA
                MeshRegion.UPPER_LID, MeshRegion.LOWER_LID -> {
                    val lash = if (region == MeshRegion.UPPER_LID) 1.0 - Shapes.smoothstep(0.25, 0.55, lv) else 1.0 - Shapes.smoothstep(0.1, 0.35, lv)
                    lash * (if (elements.lashes) 1.0 else 0.0) + (1 - lash) * (if (elements.eyelids) 1.0 else 0.0)
                }
                else -> if (elements.eyelids) 1.0 else 0.0
            }
            val occ = occlusion?.invoke(x, y) ?: 0.0
            val a = (elemA * feather * alphaScale * (1.0 - occ)).coerceIn(0.0, 1.0)
            if (a <= 0.0) continue
            val fy = ty + (by - ty) * a; val fcb = tcb + (bcb - tcb) * a; val fcr = tcr + (bcr - tcr) * a
            val r = (fy + 1.402 * fcr).roundToInt().coerceIn(0, 255)
            val g = (fy - 0.344136 * fcb - 0.714136 * fcr).roundToInt().coerceIn(0, 255)
            val b = (fy + 1.772 * fcb).roundToInt().coerceIn(0, 255)
            val nv = (tp and 0xFF000000.toInt()) or (r shl 16) or (g shl 8) or b
            if (nv != tp) changed++
            out[k] = nv
        }
        System.arraycopy(out, 0, target.pixels, 0, n)
        return EyeAppearanceReport(ref.side, changed, irisPx, covered, EyeAnatomy.foldovers(tm, rm))
    }

    /**
     * Harmonic (Laplace) colour correction on the mesh: fixed on the outer border to Target - Reference
     * (local means), interpolated over the interior vertices. Returns Y, Cb, Cr per vertex.
     */
    private fun correction(plan: EyeAppearancePlan, target: PixelPatch, ref: ReferenceEyeAppearance, occ: ((Double, Double) -> Double)?, temporal: Double): Array<DoubleArray> {
        val tm = plan.anatomy.mesh; val rm = ref.anatomy.mesh
        val nv = tm.vertices.size
        val vals = Array(3) { DoubleArray(nv) }
        val fixed = BooleanArray(nv)
        val rhoT = max(1.5, 0.045 * plan.anatomy.width)
        val rhoR = max(1.5, 0.045 * ref.anatomy.width)
        for (v in tm.borderVertices) {
            val p = tm.vertices[v]
            if (occ != null && occ(p.x, p.y) > 0.5) continue
            val a = meanYcc(target, p, rhoT) ?: continue
            val b = meanYcc(ref.plate, rm.vertices[v], rhoR) ?: continue
            for (q in 0..2) vals[q][v] = a[q] - b[q]
            fixed[v] = true
        }
        if (fixed.none { it }) return Array(3) { DoubleArray(nv) }
        for (q in 0..2) {
            val mean = (0 until nv).filter { fixed[it] }.map { vals[q][it] }.average()
            for (v in 0 until nv) if (!fixed[v]) vals[q][v] = mean
            val nb = tm.neighbours
            repeat(150) {
                for (v in 0 until nv) if (!fixed[v] && nb[v].isNotEmpty()) vals[q][v] = nb[v].sumOf { vals[q][it] } / nb[v].size
            }
        }
        val prev = previous
        if (temporal > 0.0 && prev != null && prev[0].size == nv) {
            for (q in 0..2) for (v in 0 until nv) vals[q][v] = prev[q][v] + (vals[q][v] - prev[q][v]) * temporal
        }
        previous = vals
        return vals
    }

    private fun meanYcc(p: PixelPatch, c: Vec2, rho: Double): DoubleArray? {
        val rgb = FloatArray(3)
        val s = DoubleArray(3); var m = 0
        val st = max(0.75, rho / 2)
        var dy = -rho
        while (dy <= rho + 1e-9) {
            var dx = -rho
            while (dx <= rho + 1e-9) {
                if (dx * dx + dy * dy <= rho * rho && p.sample(c.x + dx, c.y + dy, rgb)) {
                    s[0] += 0.299 * rgb[0] + 0.587 * rgb[1] + 0.114 * rgb[2]
                    s[1] += -0.168736 * rgb[0] - 0.331264 * rgb[1] + 0.5 * rgb[2]
                    s[2] += 0.5 * rgb[0] - 0.418688 * rgb[1] - 0.081312 * rgb[2]
                    m++
                }
                dx += st
            }
            dy += st
        }
        return if (m >= 3) DoubleArray(3) { s[it] / m } else null
    }

    /** Extra skin grain needed so the Reference band is not smoother than the Target skin around it. */
    private fun grainSigma(map: MeshMap, target: PixelPatch, ref: ReferenceEyeAppearance): Double {
        val w = map.width; val h = map.height
        var st = 0.0; var nt = 0; var sr = 0.0; var nr = 0
        val rgb = FloatArray(3); val rgb2 = FloatArray(3)
        fun lum(p: Int) = 0.299 * (p ushr 16 and 255) + 0.587 * (p ushr 8 and 255) + 0.114 * (p and 255)
        for (j in 1 until h - 1) for (i in 1 until w - 1) {
            val k = j * w + i
            if (!map.covered(k) || map.level[k] < 1.2f || map.level[k] > 1.95f) continue
            val c = lum(target.pixels[k])
            val avg = (lum(target.pixels[k - 1]) + lum(target.pixels[k + 1]) + lum(target.pixels[k - w]) + lum(target.pixels[k + w])) / 4
            st += (c - avg) * (c - avg); nt++
            val sx = map.sx[k].toDouble(); val sy = map.sy[k].toDouble()
            if (ref.plate.sample(sx, sy, rgb)) {
                var a = 0.0; var m = 0
                for ((ox, oy) in listOf(1.0 to 0.0, -1.0 to 0.0, 0.0 to 1.0, 0.0 to -1.0)) if (ref.plate.sample(sx + ox, sy + oy, rgb2)) { a += 0.299 * rgb2[0] + 0.587 * rgb2[1] + 0.114 * rgb2[2]; m++ }
                if (m == 4) { val d = 0.299 * rgb[0] + 0.587 * rgb[1] + 0.114 * rgb[2] - a / 4; sr += d * d; nr++ }
            }
        }
        if (nt < 20 || nr < 20) return 0.0
        val t = sqrt(st / nt); val r = sqrt(sr / nr)
        return if (t > r * 1.15) min(8.0, sqrt(t * t - r * r)) else 0.0
    }

    companion object {
        /** Deterministic noise in [-1, 1] attached to the Reference position (stable between frames). */
        fun hashNoise(x: Float, y: Float): Double {
            var h = (x * 2).roundToInt() * 73856093 xor (y * 2).roundToInt() * 19349663
            h = h xor (h ushr 13); h *= 0x5bd1e995; h = h xor (h ushr 15)
            return ((h and 0xFFFF) / 32767.5 - 1.0) * 0.9
        }
    }
}
