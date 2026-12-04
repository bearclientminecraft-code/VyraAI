package com.vyra.eyetransfer.data.transfer

import android.graphics.Bitmap
import com.vyra.eyetransfer.domain.appearance.PixelSurface
import com.vyra.eyetransfer.domain.transfer.PixelPatch
import com.vyra.eyetransfer.domain.transfer.PixelRect

/** [PixelSurface] over a (mutable for writes) ARGB_8888 Bitmap. */
class BitmapSurface(private val bitmap: Bitmap) : PixelSurface {
    override val width: Int get() = bitmap.width
    override val height: Int get() = bitmap.height

    override fun read(r: PixelRect): PixelPatch {
        val px = IntArray(r.width * r.height)
        if (r.width > 0 && r.height > 0) bitmap.getPixels(px, 0, r.width, r.left, r.top, r.width, r.height)
        return PixelPatch(r, px)
    }

    override fun write(p: PixelPatch) {
        val r = p.rect
        if (r.width > 0 && r.height > 0) bitmap.setPixels(p.pixels, 0, r.width, r.left, r.top, r.width, r.height)
    }
}
