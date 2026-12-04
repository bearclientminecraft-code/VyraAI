package com.vyra.eyetransfer.data.video

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import com.vyra.eyetransfer.domain.videorender.DecodedFrame
import com.vyra.eyetransfer.domain.videorender.FramePixels
import com.vyra.eyetransfer.domain.videorender.FrameSource
import com.vyra.eyetransfer.domain.videorender.VideoStreamInfo

/** Facts about a video file read without decoding it. */
data class VideoProbe(
    val codedWidth: Int,
    val codedHeight: Int,
    val rotationDegrees: Int,
    val durationUs: Long,
    val frameRate: Double,
    val bitRate: Int,
    val videoMime: String,
    val audioMime: String?
) {
    /** Size as displayed (rotation applied). */
    val displayWidth: Int get() = if (rotationDegrees % 180 == 0) codedWidth else codedHeight
    val displayHeight: Int get() = if (rotationDegrees % 180 == 0) codedHeight else codedWidth

    companion object {
        fun read(path: String): VideoProbe {
            val ex = MediaExtractor()
            try {
                ex.setDataSource(path)
                var video: MediaFormat? = null
                var audio: MediaFormat? = null
                for (i in 0 until ex.trackCount) {
                    val f = ex.getTrackFormat(i)
                    val mime = f.getString(MediaFormat.KEY_MIME) ?: continue
                    if (mime.startsWith("video/") && video == null) video = f
                    if (mime.startsWith("audio/") && audio == null) audio = f
                }
                val v = video ?: throw IllegalArgumentException("no_video_track")
                val mmr = MediaMetadataRetriever()
                val (rotation, metaBitrate, metaFps) = try {
                    mmr.setDataSource(path)
                    Triple(
                        mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0,
                        mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toIntOrNull() ?: 0,
                        if (android.os.Build.VERSION.SDK_INT >= 28) {
                            val count = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT)?.toDoubleOrNull()
                            val dur = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toDoubleOrNull()
                            if (count != null && dur != null && dur > 0) count * 1000.0 / dur else 0.0
                        } else 0.0
                    )
                } finally { runCatching { mmr.release() } }
                val fps = when {
                    v.containsKey(MediaFormat.KEY_FRAME_RATE) -> runCatching { v.getInteger(MediaFormat.KEY_FRAME_RATE).toDouble() }
                        .getOrElse { runCatching { v.getFloat(MediaFormat.KEY_FRAME_RATE).toDouble() }.getOrDefault(0.0) }
                    else -> 0.0
                }.let { if (it > 0) it else if (metaFps > 0) metaFps else 30.0 }
                val dur = if (v.containsKey(MediaFormat.KEY_DURATION)) v.getLong(MediaFormat.KEY_DURATION) else 0L
                val br = if (v.containsKey(MediaFormat.KEY_BIT_RATE)) v.getInteger(MediaFormat.KEY_BIT_RATE) else metaBitrate
                return VideoProbe(
                    v.getInteger(MediaFormat.KEY_WIDTH), v.getInteger(MediaFormat.KEY_HEIGHT), ((rotation % 360) + 360) % 360,
                    dur, fps, br, v.getString(MediaFormat.KEY_MIME)!!, audio?.getString(MediaFormat.KEY_MIME)
                )
            } finally { ex.release() }
        }
    }
}

/**
 * Hardware decoding with MediaCodec (ByteBuffer/Image output, YUV 4:2:0 flexible). Frames are
 * converted to ARGB, scaled to the requested size and rotated upright one at a time; the buffers are
 * reused, so memory does not grow with the video length. Timestamps are the decoder's
 * presentation times (variable frame rate stays variable).
 */
class MediaCodecFrameSource(
    private val path: String,
    private val probe: VideoProbe,
    /** Upright output size (even numbers). */
    private val outWidth: Int,
    private val outHeight: Int
) : FrameSource {
    private val extractor = MediaExtractor()
    private val codec: MediaCodec
    private var inputDone = false
    private var outputDone = false
    private val bufferInfo = MediaCodec.BufferInfo()
    private val scaledW = if (probe.rotationDegrees % 180 == 0) outWidth else outHeight
    private val scaledH = if (probe.rotationDegrees % 180 == 0) outHeight else outWidth
    private val scaled = IntArray(scaledW * scaledH)
    private val upright = IntArray(outWidth * outHeight)
    private var yBuf = ByteArray(0); private var uBuf = ByteArray(0); private var vBuf = ByteArray(0)
    private var released = false

    override val info: VideoStreamInfo = VideoStreamInfo(outWidth, outHeight, probe.durationUs, probe.frameRate, probe.rotationDegrees, probe.audioMime != null)

    init {
        extractor.setDataSource(path)
        var track = -1
        for (i in 0 until extractor.trackCount) {
            if (extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true) { track = i; break }
        }
        require(track >= 0) { "no_video_track" }
        extractor.selectTrack(track)
        val format = extractor.getTrackFormat(track)
        format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
        codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
        try {
            codec.configure(format, null, null, 0)
            codec.start()
        } catch (e: Exception) {
            codec.release(); extractor.release(); throw e
        }
    }

    override fun next(): DecodedFrame? {
        while (!outputDone) {
            if (!inputDone) {
                val inIndex = codec.dequeueInputBuffer(TIMEOUT_US)
                if (inIndex >= 0) {
                    val buf = codec.getInputBuffer(inIndex)!!
                    val size = extractor.readSampleData(buf, 0)
                    if (size < 0) {
                        codec.queueInputBuffer(inIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputDone = true
                    } else {
                        codec.queueInputBuffer(inIndex, 0, size, extractor.sampleTime, 0)
                        extractor.advance()
                    }
                }
            }
            val outIndex = codec.dequeueOutputBuffer(bufferInfo, TIMEOUT_US)
            if (outIndex < 0) continue
            if (bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
            if (bufferInfo.size <= 0 && outputDone) { codec.releaseOutputBuffer(outIndex, false); return null }
            val image = codec.getOutputImage(outIndex)
            if (image == null) { codec.releaseOutputBuffer(outIndex, false); continue }
            val pts = bufferInfo.presentationTimeUs
            try {
                val crop = image.cropRect
                val w = crop.width(); val h = crop.height()
                val planes = image.planes
                yBuf = copyPlane(planes[0].buffer, yBuf)
                uBuf = copyPlane(planes[1].buffer, uBuf)
                vBuf = copyPlane(planes[2].buffer, vBuf)
                val yOff = crop.top * planes[0].rowStride + crop.left
                val y = if (yOff == 0) yBuf else yBuf.copyOfRange(yOff, yBuf.size)
                val uvOff = (crop.top / 2) * planes[1].rowStride + (crop.left / 2) * planes[1].pixelStride
                val u = if (uvOff == 0) uBuf else uBuf.copyOfRange(uvOff, uBuf.size)
                val v = if (uvOff == 0) vBuf else vBuf.copyOfRange(uvOff, vBuf.size)
                FramePixels.yuvToArgb(y, planes[0].rowStride, u, v, planes[1].rowStride, planes[1].pixelStride, w, h, scaled, scaledW, scaledH)
            } finally {
                image.close()
                codec.releaseOutputBuffer(outIndex, false)
            }
            val (argb, fw, fh) = FramePixels.rotate(scaled, scaledW, scaledH, probe.rotationDegrees, upright)
            return DecodedFrame(pts, fw, fh, argb)
        }
        return null
    }

    private fun copyPlane(b: java.nio.ByteBuffer, reuse: ByteArray): ByteArray {
        val n = b.remaining()
        val out = if (reuse.size >= n) reuse else ByteArray(n)
        b.get(out, 0, n)
        return out
    }

    override fun close() {
        if (released) return
        released = true
        runCatching { codec.stop() }
        runCatching { codec.release() }
        runCatching { extractor.release() }
    }

    companion object { const val TIMEOUT_US = 10_000L }
}
