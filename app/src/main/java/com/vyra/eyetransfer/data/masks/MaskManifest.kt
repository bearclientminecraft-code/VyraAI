package com.vyra.eyetransfer.data.masks

import com.vyra.eyetransfer.core.json.MiniJson
import com.vyra.eyetransfer.core.masks.Geometry
import com.vyra.eyetransfer.domain.masks.Pt
import com.vyra.eyetransfer.domain.masks.Circle
import com.vyra.eyetransfer.domain.masks.ClosedShape
import com.vyra.eyetransfer.domain.masks.EyeLayerParams
import com.vyra.eyetransfer.domain.masks.EyeMask
import com.vyra.eyetransfer.domain.masks.IntRect
import com.vyra.eyetransfer.domain.masks.MaskSet
import com.vyra.eyetransfer.domain.masks.MaskWarning
import com.vyra.eyetransfer.domain.masks.PupilSource
import com.vyra.eyetransfer.domain.masks.RegionId
import com.vyra.eyetransfer.domain.masks.ShapeMask
import com.vyra.eyetransfer.domain.masks.ShapePoint
import kotlin.math.atan2
import kotlin.math.hypot

class MaskFormatException(message: String, val unsupportedVersion: Boolean = false) : Exception(message)

/** Identity of the stored source photo a mask set belongs to. Masks are never applied to another photo. */
data class SourceFingerprint(
    val sha256: String,
    val sizeBytes: Long,
    val displayName: String,
    val storedWidth: Int,
    val storedHeight: Int,
    val exifOrientation: Int,
    /** Size of the oriented image all mask coordinates refer to. */
    val orientedWidth: Int,
    val orientedHeight: Int
) {
    /** Same file content and the same interpretation of it. The display name is irrelevant. */
    fun sameSourceAs(o: SourceFingerprint) =
        sha256 == o.sha256 && sizeBytes == o.sizeBytes && exifOrientation == o.exifOrientation &&
            orientedWidth == o.orientedWidth && orientedHeight == o.orientedHeight
}

/** One exported mask image: [file] is relative to the mask directory; null = the layer is empty. */
data class SavedLayer(val regionKey: String, val layerKey: String, val file: String?, val rect: IntRect?)

data class MaskDocument(
    val source: SourceFingerprint,
    val current: MaskSet,
    /** The automatic result, kept so "reset" still works after a restart. */
    val detected: MaskSet,
    val layers: List<SavedLayer>,
    val createdAt: Long,
    val updatedAt: Long
)

/**
 * masks.json (schemaVersion 1). Coordinates: continuous pixels of the ORIENTED full-resolution image
 * (EXIF applied), origin top-left, x right, y down; pixel i covers [i, i+1). The "transfer" block holds
 * ready-to-use numbers for the later Eye Transfer stage and is ignored when reading.
 *
 * Mask PNGs are 8-bit grayscale, cropped to the layer's content; "x","y" of a layer give the position
 * of the PNG's top-left pixel in the oriented image. Evolve by bumping [CURRENT_VERSION].
 */
object MaskManifest {
    const val CURRENT_VERSION = 1
    const val COORDINATE_SPACE = "oriented-pixels; origin top-left; x right; y down; pixel i covers [i,i+1)"

    fun encode(doc: MaskDocument): String {
        val root = linkedMapOf<String, Any?>(
            "schemaVersion" to CURRENT_VERSION.toLong(),
            "coordinateSpace" to COORDINATE_SPACE,
            "createdAt" to doc.createdAt,
            "updatedAt" to doc.updatedAt,
            "source" to linkedMapOf<String, Any?>(
                "sha256" to doc.source.sha256,
                "sizeBytes" to doc.source.sizeBytes,
                "displayName" to doc.source.displayName,
                "storedWidth" to doc.source.storedWidth.toLong(),
                "storedHeight" to doc.source.storedHeight.toLong(),
                "exifOrientation" to doc.source.exifOrientation.toLong(),
                "orientedWidth" to doc.source.orientedWidth.toLong(),
                "orientedHeight" to doc.source.orientedHeight.toLong()
            ),
            "current" to encodeSet(doc.current),
            "detected" to encodeSet(doc.detected),
            "layers" to doc.layers.map { l ->
                val m = linkedMapOf<String, Any?>("region" to l.regionKey, "layer" to l.layerKey, "empty" to (l.file == null))
                if (l.file != null && l.rect != null) {
                    m["file"] = l.file
                    m["x"] = l.rect.left.toLong(); m["y"] = l.rect.top.toLong()
                    m["width"] = l.rect.width.toLong(); m["height"] = l.rect.height.toLong()
                }
                m
            },
            "transfer" to transferBlock(doc.current)
        )
        return MiniJson.stringify(root)
    }

    fun decode(text: String): MaskDocument {
        val parsed = try {
            MiniJson.parse(text)
        } catch (e: MiniJson.ParseException) {
            throw MaskFormatException("Not valid JSON")
        }
        val root = obj(parsed, "root")
        val version = (root["schemaVersion"] as? Long)?.toInt() ?: throw MaskFormatException("schemaVersion is missing")
        if (version > CURRENT_VERSION) throw MaskFormatException("Newer format $version", unsupportedVersion = true)
        if (version < 1) throw MaskFormatException("Bad schemaVersion $version")
        val src = obj(root["source"], "source")
        val source = SourceFingerprint(
            sha256 = str(src["sha256"], "sha256"),
            sizeBytes = long(src["sizeBytes"], "sizeBytes"),
            displayName = str(src["displayName"], "displayName"),
            storedWidth = int(src["storedWidth"], "storedWidth"),
            storedHeight = int(src["storedHeight"], "storedHeight"),
            exifOrientation = int(src["exifOrientation"], "exifOrientation"),
            orientedWidth = int(src["orientedWidth"], "orientedWidth"),
            orientedHeight = int(src["orientedHeight"], "orientedHeight")
        )
        val layers = list(root["layers"], "layers").map { raw ->
            val m = obj(raw, "layer")
            val empty = m["empty"] as? Boolean ?: throw MaskFormatException("layer.empty is missing")
            if (empty) {
                SavedLayer(str(m["region"], "region"), str(m["layer"], "layer"), null, null)
            } else {
                val x = int(m["x"], "x"); val y = int(m["y"], "y")
                val w = int(m["width"], "width"); val h = int(m["height"], "height")
                if (w <= 0 || h <= 0) throw MaskFormatException("layer size must be positive")
                if (x < 0 || y < 0 || x.toLong() + w > Int.MAX_VALUE || y.toLong() + h > Int.MAX_VALUE) {
                    throw MaskFormatException("layer position is out of range")
                }
                SavedLayer(str(m["region"], "region"), str(m["layer"], "layer"), str(m["file"], "file"), IntRect(x, y, x + w, y + h))
            }
        }
        return MaskDocument(
            source = source,
            current = decodeSet(obj(root["current"], "current")),
            detected = decodeSet(obj(root["detected"], "detected")),
            layers = layers,
            createdAt = long(root["createdAt"], "createdAt"),
            updatedAt = long(root["updatedAt"], "updatedAt")
        )
    }

    // ---- mask set -------------------------------------------------------------------------------

    private fun encodeSet(s: MaskSet): Map<String, Any?> = linkedMapOf(
        "imageWidth" to s.imageWidth.toLong(),
        "imageHeight" to s.imageHeight.toLong(),
        "warnings" to s.warnings.map { it.name },
        "regions" to listOf(
            encodeEye(s.leftEye), encodeEye(s.rightEye),
            encodeShape(s.leftBrow), encodeShape(s.rightBrow), encodeShape(s.noseBridge)
        )
    )

    private fun encodeEye(e: EyeMask): Map<String, Any?> = linkedMapOf(
        "id" to e.id.key,
        "edited" to e.edited,
        "opening" to encodeShapePoints(e.opening),
        "iris" to encodeCircle(e.iris),
        "pupil" to encodeCircle(e.pupil),
        "pupilSource" to e.pupilSource.name,
        "params" to linkedMapOf<String, Any?>(
            "lidBandRatio" to e.params.lidBandRatio.toDouble(),
            "surroundRatio" to e.params.surroundRatio.toDouble(),
            "edgeSoftnessPx" to e.params.edgeSoftnessPx.toDouble()
        )
    )

    private fun encodeShape(m: ShapeMask): Map<String, Any?> = linkedMapOf(
        "id" to m.id.key, "edited" to m.edited, "shape" to encodeShapePoints(m.shape)
    )

    private fun encodeShapePoints(s: ClosedShape): List<Any?> =
        s.points.map { linkedMapOf<String, Any?>("x" to it.p.x.toDouble(), "y" to it.p.y.toDouble(), "sharp" to it.sharp) }

    private fun encodeCircle(c: Circle): Map<String, Any?> =
        linkedMapOf("x" to c.center.x.toDouble(), "y" to c.center.y.toDouble(), "r" to c.radius.toDouble())

    private fun decodeSet(m: Map<String, Any?>): MaskSet {
        val w = int(m["imageWidth"], "imageWidth")
        val h = int(m["imageHeight"], "imageHeight")
        if (w <= 0 || h <= 0) throw MaskFormatException("image size must be positive")
        val regions = list(m["regions"], "regions").map { obj(it, "region") }
        fun find(id: RegionId) = regions.firstOrNull { it["id"] == id.key } ?: throw MaskFormatException("region ${id.key} is missing")
        val warnings = list(m["warnings"], "warnings").mapNotNull { name -> MaskWarning.entries.firstOrNull { it.name == name } }.toSet()
        return try {
            MaskSet(
                imageWidth = w, imageHeight = h,
                leftEye = decodeEye(RegionId.LEFT_EYE, find(RegionId.LEFT_EYE), w, h),
                rightEye = decodeEye(RegionId.RIGHT_EYE, find(RegionId.RIGHT_EYE), w, h),
                leftBrow = decodeShape(RegionId.LEFT_BROW, find(RegionId.LEFT_BROW), w, h),
                rightBrow = decodeShape(RegionId.RIGHT_BROW, find(RegionId.RIGHT_BROW), w, h),
                noseBridge = decodeShape(RegionId.NOSE_BRIDGE, find(RegionId.NOSE_BRIDGE), w, h),
                warnings = warnings
            )
        } catch (e: IllegalArgumentException) {
            throw MaskFormatException("Invalid region data: ${e.message}")
        }
    }

    private fun decodeEye(id: RegionId, m: Map<String, Any?>, w: Int, h: Int): EyeMask {
        val params = obj(m["params"], "params")
        val source = PupilSource.entries.firstOrNull { it.name == m["pupilSource"] } ?: throw MaskFormatException("pupilSource is unknown")
        val layerParams = EyeLayerParams(
            lidBandRatio = float(params["lidBandRatio"], "lidBandRatio"),
            surroundRatio = float(params["surroundRatio"], "surroundRatio"),
            edgeSoftnessPx = float(params["edgeSoftnessPx"], "edgeSoftnessPx")
        )
        // The editor clamps these; a file outside the same ranges was not written by it.
        if (layerParams.lidBandRatio !in EyeLayerParams.MIN_LID_BAND..EyeLayerParams.MAX_LID_BAND ||
            layerParams.surroundRatio !in EyeLayerParams.MIN_SURROUND..EyeLayerParams.MAX_SURROUND ||
            layerParams.edgeSoftnessPx !in EyeLayerParams.MIN_SOFTNESS..EyeLayerParams.MAX_SOFTNESS
        ) throw MaskFormatException("layer parameters are out of range")
        return EyeMask(
            id = id,
            opening = decodeShapePoints(m["opening"], w, h),
            iris = decodeCircle(m["iris"], w, h),
            pupil = decodeCircle(m["pupil"], w, h),
            pupilSource = source,
            params = layerParams,
            edited = m["edited"] as? Boolean ?: false
        )
    }

    private fun decodeShape(id: RegionId, m: Map<String, Any?>, w: Int, h: Int) =
        ShapeMask(id, decodeShapePoints(m["shape"], w, h), m["edited"] as? Boolean ?: false)

    private fun decodeShapePoints(v: Any?, w: Int, h: Int): ClosedShape {
        val pts = list(v, "points").map { raw ->
            val p = obj(raw, "point")
            val pt = Pt(float(p["x"], "x"), float(p["y"], "y"))
            if (!Geometry.isFinite(pt) || pt.x < 0f || pt.y < 0f || pt.x > w || pt.y > h) throw MaskFormatException("point outside the image")
            ShapePoint(pt, p["sharp"] as? Boolean ?: false)
        }
        if (pts.size < ClosedShape.MIN_POINTS) throw MaskFormatException("too few points")
        return ClosedShape(pts)
    }

    private fun decodeCircle(v: Any?, w: Int, h: Int): Circle {
        val c = obj(v, "circle")
        val center = Pt(float(c["x"], "x"), float(c["y"], "y"))
        val r = float(c["r"], "r")
        if (!Geometry.isFinite(center) || !(r > 0f) || !r.isFinite() || r > maxOf(w, h) ||
            center.x < 0f || center.y < 0f || center.x > w || center.y > h
        ) {
            throw MaskFormatException("bad circle")
        }
        return Circle(center, r)
    }

    // ---- numbers for the Eye Transfer stage -----------------------------------------------------

    /**
     * Per region: tight bounding box and centroid of the outline; per eye also the two corners
     * (outer = the sharp point farther from the nose-bridge centroid), the corner-to-corner axis and
     * the iris/pupil circles. Corners are omitted if the opening does not have exactly two sharp points.
     */
    private fun transferBlock(s: MaskSet): Map<String, Any?> {
        val bridgeCentroid = Geometry.centroid(Geometry.sampleClosed(s.noseBridge.shape.points))
        val out = linkedMapOf<String, Any?>()
        for (id in listOf(RegionId.LEFT_EYE, RegionId.RIGHT_EYE, RegionId.LEFT_BROW, RegionId.RIGHT_BROW, RegionId.NOSE_BRIDGE)) {
            val poly = Geometry.sampleClosed(s.outline(id).points)
            val b = Geometry.bounds(poly)
            val c = Geometry.centroid(poly)
            val m = linkedMapOf<String, Any?>(
                "bounds" to linkedMapOf<String, Any?>(
                    "left" to b.left.toDouble(), "top" to b.top.toDouble(), "right" to b.right.toDouble(), "bottom" to b.bottom.toDouble()
                ),
                "centroid" to point(c)
            )
            if (id.kind == com.vyra.eyetransfer.domain.masks.RegionKind.EYE) {
                val e = s.eye(id)
                val sharp = e.opening.points.filter { it.sharp }.map { it.p }
                if (sharp.size == 2) {
                    val (outer, inner) = if (dist(sharp[0], bridgeCentroid) >= dist(sharp[1], bridgeCentroid)) sharp[0] to sharp[1] else sharp[1] to sharp[0]
                    m["outerCorner"] = point(outer)
                    m["innerCorner"] = point(inner)
                    m["axisAngleRad"] = atan2((inner.y - outer.y).toDouble(), (inner.x - outer.x).toDouble())
                    m["widthPx"] = dist(outer, inner).toDouble()
                }
                m["iris"] = encodeCircle(e.iris)
                m["pupil"] = encodeCircle(e.pupil)
                m["pupilSource"] = e.pupilSource.name
            }
            out[id.key] = m
        }
        return out
    }

    private fun point(p: Pt) = linkedMapOf<String, Any?>("x" to p.x.toDouble(), "y" to p.y.toDouble())
    private fun dist(a: Pt, b: Pt) = hypot(a.x - b.x, a.y - b.y)

    // ---- typed access ---------------------------------------------------------------------------

    @Suppress("UNCHECKED_CAST")
    private fun obj(v: Any?, what: String): Map<String, Any?> =
        (v as? Map<String, Any?>) ?: throw MaskFormatException("$what must be an object")

    private fun list(v: Any?, what: String): List<Any?> = (v as? List<Any?>) ?: throw MaskFormatException("$what must be an array")
    private fun str(v: Any?, what: String): String = (v as? String) ?: throw MaskFormatException("$what must be a string")
    private fun long(v: Any?, what: String): Long = (v as? Long) ?: throw MaskFormatException("$what must be an integer")
    private fun int(v: Any?, what: String): Int {
        val l = long(v, what)
        if (l < Int.MIN_VALUE || l > Int.MAX_VALUE) throw MaskFormatException("$what is out of range")
        return l.toInt()
    }
    private fun float(v: Any?, what: String): Float {
        val d = when (v) {
            is Double -> v
            is Long -> v.toDouble()
            else -> throw MaskFormatException("$what must be a number")
        }
        if (!d.isFinite()) throw MaskFormatException("$what must be finite")
        return d.toFloat()
    }
}
