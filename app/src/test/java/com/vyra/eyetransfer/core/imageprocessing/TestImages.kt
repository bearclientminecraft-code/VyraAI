package com.vyra.eyetransfer.core.imageprocessing

import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.util.Random
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import javax.imageio.ImageWriteParam

/** Generates real encoded JPEG/PNG files for JVM tests (via javax.imageio). */
object TestImages {
    fun noise(w: Int, h: Int, seed: Long = 1L): BufferedImage {
        val img = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
        val r = Random(seed)
        for (y in 0 until h) for (x in 0 until w) img.setRGB(x, y, r.nextInt(0x1000000))
        return img
    }

    fun jpeg(img: BufferedImage, progressive: Boolean = false): ByteArray {
        val writer = ImageIO.getImageWritersByFormatName("jpeg").next()
        val param = writer.getDefaultWriteParam()
        param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT)
        param.setCompressionQuality(0.9f)
        if (progressive) param.setProgressiveMode(ImageWriteParam.MODE_DEFAULT)
        val bos = ByteArrayOutputStream()
        ImageIO.createImageOutputStream(bos).use { ios ->
            writer.setOutput(ios)
            writer.write(null, IIOImage(img, null, null), param)
        }
        writer.dispose()
        return bos.toByteArray()
    }

    fun png(img: BufferedImage): ByteArray {
        val bos = ByteArrayOutputStream()
        ImageIO.write(img, "png", bos)
        return bos.toByteArray()
    }
}
