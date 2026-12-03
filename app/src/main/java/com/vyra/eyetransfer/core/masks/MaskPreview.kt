package com.vyra.eyetransfer.core.masks

import com.vyra.eyetransfer.domain.masks.AlphaLayer
import com.vyra.eyetransfer.domain.masks.EyeLayer
import com.vyra.eyetransfer.domain.masks.IntRect

/**
 * Colours the layers of one region into a single translucent ARGB picture (straight alpha packed as
 * 0xAARRGGBB) so the user can see what the masks cover. Pure: the caller turns it into a Bitmap.
 */
object MaskPreview {
    class Image(val rect: IntRect, val argb: IntArray)

    private const val SURROUND = 0x3030A0FF.toInt()
    private const val LIDS = 0x50FFD740
    private const val OPENING = 0x5000E5FF
    private const val IRIS = 0x6069F0AE
    private const val PUPIL = 0x90FF5252.toInt()
    private const val SHAPE = 0x70FFAB40

    fun eye(layers: Map<EyeLayer, AlphaLayer?>): Image? = compose(
        listOf(
            layers[EyeLayer.SURROUND] to SURROUND, layers[EyeLayer.EYELIDS] to LIDS,
            layers[EyeLayer.OPENING] to OPENING, layers[EyeLayer.IRIS] to IRIS, layers[EyeLayer.PUPIL] to PUPIL
        )
    )

    fun shape(layer: AlphaLayer?): Image? = compose(listOf(layer to SHAPE))

    /** Layers are painted in list order, later ones on top. */
    internal fun compose(parts: List<Pair<AlphaLayer?, Int>>): Image? {
        val present = parts.filter { it.first != null }
        if (present.isEmpty()) return null
        val left = present.minOf { it.first!!.rect.left }
        val top = present.minOf { it.first!!.rect.top }
        val right = present.maxOf { it.first!!.rect.right }
        val bottom = present.maxOf { it.first!!.rect.bottom }
        val rect = IntRect(left, top, right, bottom)
        val w = rect.width
        val out = IntArray(Math.multiplyExact(w, rect.height))
        for ((layer, color) in present) {
            layer!!
            val a0 = (color ushr 24) and 0xFF
            val cr = (color shr 16) and 0xFF
            val cg = (color shr 8) and 0xFF
            val cb = color and 0xFF
            for (y in 0 until layer.rect.height) {
                for (x in 0 until layer.rect.width) {
                    val cov = layer.data[y * layer.rect.width + x].toInt() and 0xFF
                    if (cov == 0) continue
                    val srcA = a0 * cov / 255
                    val idx = (layer.rect.top - top + y) * w + (layer.rect.left - left + x)
                    val dst = out[idx]
                    val dstA = (dst ushr 24) and 0xFF
                    val outA = srcA + dstA * (255 - srcA) / 255
                    if (outA == 0) continue
                    fun mix(s: Int, d: Int) = (s * srcA + d * dstA * (255 - srcA) / 255) / outA
                    val r = mix(cr, (dst shr 16) and 0xFF)
                    val g = mix(cg, (dst shr 8) and 0xFF)
                    val b = mix(cb, dst and 0xFF)
                    out[idx] = (outA shl 24) or (r.coerceIn(0, 255) shl 16) or (g.coerceIn(0, 255) shl 8) or b.coerceIn(0, 255)
                }
            }
        }
        return Image(rect, out)
    }
}
