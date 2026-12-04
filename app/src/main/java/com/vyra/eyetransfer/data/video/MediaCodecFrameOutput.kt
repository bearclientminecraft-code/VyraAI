package com.vyra.eyetransfer.data.video

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Build
import com.vyra.eyetransfer.domain.videorender.AvInterleave
import com.vyra.eyetransfer.domain.videorender.DecodedFrame
import com.vyra.eyetransfer.domain.videorender.FrameOutput
import com.vyra.eyetransfer.domain.videorender.FramePixels
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

class UnsupportedAudioException(val mime: String) : Exception("audio_unsupported:$mime")

/** H.264 encoder capabilities of this phone. */
object AvcEncoderSupport {
    const val MIME = MediaFormat.MIMETYPE_VIDEO_AVC

    private fun caps(): MediaCodecInfo.VideoCapabilities? = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
        .filter { it.isEncoder && it.supportedTypes.any { t -> t.equals(MIME, true) } }
        .mapNotNull { runCatching { it.getCapabilitiesForType(MIME).videoCapabilities }.getOrNull() }
        .firstOrNull()

    /** Largest size <= (w, h) with the same aspect that the encoder accepts (even, aligned). */
    fun fit(w: Int, h: Int): Pair<Int, Int> {
        val c = caps() ?: return Pair(w and 1.inv(), h and 1.inv())
        var s = 1.0
        repeat(40) {
            val aw = max(c.widthAlignment, 2); val ah = max(c.heightAlignment, 2)
            val tw = ((w * s).toInt() / aw) * aw
            val th = ((h * s).toInt() / ah) * ah
            if (tw >= 64 && th >= 64 && c.isSizeSupported(tw, th)) return Pair(tw, th)
            s *= 0.9
        }
        return Pair(w and 1.inv(), h and 1.inv())
    }
}

/**
 * MediaCodec H.264 encoder + MediaMuxer (MP4). Frames keep their original presentation
 * timestamps. The original audio track is copied sample by sample (no re-encoding, so no quality
 * loss and no drift) and interleaved with the video by timestamp ([AvInterleave]). If the audio codec
 * cannot be stored in MP4 the export fails with [UnsupportedAudioException] instead of dropping it.
 * The file is written to [file]; [abort] deletes it.
 */
class MediaCodecFrameOutput(
    private val file: File,
    private val width: Int,
    private val height: Int,
    frameRate: Double,
    bitRate: Int,
    audioSourcePath: String?
) : FrameOutput {
    private val encoder: MediaCodec = MediaCodec.createEncoderByType(AvcEncoderSupport.MIME)
    private val muxer: MediaMuxer
    private val info = MediaCodec.BufferInfo()
    private var videoTrack = -1
    private var audioTrack = -1
    private var muxerStarted = false
    private var lastVideoPts = -1L
    private var released = false
    private val audioExtractor: MediaExtractor?
    private var audioFormat: MediaFormat? = null
    private var audioBuffer: ByteBuffer? = null
    private var audioDone = true
    private val yPlane = ByteArray(width * height)
    private val uPlane = ByteArray((width / 2) * (height / 2))
    private val vPlane = ByteArray((width / 2) * (height / 2))
    private val audioInfo = MediaCodec.BufferInfo()

    init {
        var ex: MediaExtractor? = null
        try {
            if (audioSourcePath != null) {
                ex = MediaExtractor().apply { setDataSource(audioSourcePath) }
                for (i in 0 until ex.trackCount) {
                    val f = ex.getTrackFormat(i)
                    val mime = f.getString(MediaFormat.KEY_MIME) ?: continue
                    if (mime.startsWith("audio/")) {
                        if (!muxable(mime)) throw UnsupportedAudioException(mime)
                        ex.selectTrack(i); audioFormat = f; audioDone = false
                        val maxSize = if (f.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) f.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE) else 256 * 1024
                        audioBuffer = ByteBuffer.allocateDirect(max(maxSize, 64 * 1024))
                        break
                    }
                }
                if (audioFormat == null) { ex.release(); ex = null }
            }
            audioExtractor = ex
            val fmt = MediaFormat.createVideoFormat(AvcEncoderSupport.MIME, width, height).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
                setInteger(MediaFormat.KEY_BIT_RATE, bitRate)
                setInteger(MediaFormat.KEY_FRAME_RATE, frameRate.roundToInt().coerceIn(1, 240))
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            }
            encoder.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            encoder.start()
            file.parentFile?.mkdirs()
            muxer = MediaMuxer(file.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            // Frames are already upright: no orientation hint needed (rotation metadata = 0).
            audioFormat?.let { audioTrack = muxer.addTrack(it) }
        } catch (e: Throwable) {
            runCatching { encoder.release() }
            runCatching { ex?.release() }
            file.delete()
            throw e
        }
    }

    override fun write(frame: DecodedFrame) {
        require(frame.width == width && frame.height == height) { "frame_size_changed" }
        FramePixels.argbToYuv(frame.argb, width, height, yPlane, width, uPlane, vPlane, width / 2, 1)
        var index: Int
        while (true) {
            index = encoder.dequeueInputBuffer(TIMEOUT_US)
            if (index >= 0) break
            drain(false)
        }
        val image = encoder.getInputImage(index) ?: throw IllegalStateException("encoder_input_image")
        val planes = image.planes
        val yp = planes[0]
        val yb = yp.buffer
        for (j in 0 until height) {
            if (yp.pixelStride == 1) { yb.position(j * yp.rowStride); yb.put(yPlane, j * width, width) }
            else for (i in 0 until width) yb.put(j * yp.rowStride + i * yp.pixelStride, yPlane[j * width + i])
        }
        val cw = width / 2; val ch = height / 2
        for ((plane, src) in listOf(planes[1] to uPlane, planes[2] to vPlane)) {
            val buf = plane.buffer; val rs = plane.rowStride; val ps = plane.pixelStride
            for (j in 0 until ch) for (i in 0 until cw) buf.put(j * rs + i * ps, src[j * cw + i])
        }
        encoder.queueInputBuffer(index, 0, width * height * 3 / 2, frame.ptsUs, 0)
        drain(false)
    }

    private fun drain(endOfStream: Boolean) {
        var idleLoops = 0
        while (true) {
            val out = encoder.dequeueOutputBuffer(info, TIMEOUT_US)
            when {
                out == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                    if (!endOfStream || ++idleLoops > MAX_IDLE_LOOPS) return
                }
                out == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    check(!muxerStarted) { "format_changed_twice" }
                    videoTrack = muxer.addTrack(encoder.outputFormat)
                    muxer.start(); muxerStarted = true
                }
                out >= 0 -> {
                    val buf = encoder.getOutputBuffer(out)!!
                    if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                    if (info.size > 0 && muxerStarted) {
                        buf.position(info.offset); buf.limit(info.offset + info.size)
                        muxer.writeSampleData(videoTrack, buf, info)
                        lastVideoPts = max(lastVideoPts, info.presentationTimeUs)
                        writeAudio(false)
                    }
                    encoder.releaseOutputBuffer(out, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                }
            }
        }
    }

    /** Copies audio samples whose time is not ahead of the written video. */
    private fun writeAudio(videoEnded: Boolean) {
        val ex = audioExtractor ?: return
        val buf = audioBuffer ?: return
        while (!audioDone && muxerStarted) {
            val t = ex.sampleTime
            if (t < 0) { audioDone = true; return }
            if (!AvInterleave.shouldWriteAudio(t, lastVideoPts, videoEnded)) return
            buf.clear()
            val size = ex.readSampleData(buf, 0)
            if (size < 0) { audioDone = true; return }
            audioInfo.set(0, size, t, if (ex.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
            muxer.writeSampleData(audioTrack, buf, audioInfo)
            ex.advance()
        }
    }

    override fun finish(): Boolean {
        var index: Int
        var tries = 0
        while (true) {
            index = encoder.dequeueInputBuffer(TIMEOUT_US)
            if (index >= 0) break
            drain(false)
            if (++tries > MAX_IDLE_LOOPS) return false
        }
        encoder.queueInputBuffer(index, 0, 0, max(0L, lastVideoPts), MediaCodec.BUFFER_FLAG_END_OF_STREAM)
        drain(true)
        if (!muxerStarted) return false
        writeAudio(true)
        muxer.stop()
        release()
        return file.length() > 0
    }

    override fun abort() {
        release()
        file.delete()
    }

    override fun close() = release()

    private fun release() {
        if (released) return
        released = true
        runCatching { encoder.stop() }
        runCatching { encoder.release() }
        runCatching { if (muxerStarted) muxer.stop() }
        runCatching { muxer.release() }
        runCatching { audioExtractor?.release() }
        muxerStarted = false
    }

    companion object {
        const val TIMEOUT_US = 10_000L
        const val MAX_IDLE_LOOPS = 500

        fun muxable(mime: String): Boolean = when (mime.lowercase()) {
            MediaFormat.MIMETYPE_AUDIO_AAC, MediaFormat.MIMETYPE_AUDIO_AMR_NB, MediaFormat.MIMETYPE_AUDIO_AMR_WB -> true
            MediaFormat.MIMETYPE_AUDIO_OPUS -> Build.VERSION.SDK_INT >= 29
            else -> false
        }

        /** Bit rate: the source's bits per pixel applied to the output size, kept in a sane range. */
        fun bitRateFor(sourceBitRate: Int, sourceW: Int, sourceH: Int, w: Int, h: Int, fps: Double): Int {
            val byPixels = (w.toLong() * h * fps.coerceIn(10.0, 60.0) * 0.12).toLong()
            val bySource = if (sourceBitRate > 0) sourceBitRate.toLong() * w * h / max(1L, sourceW.toLong() * sourceH) else 0L
            return min(max(max(byPixels, bySource), 1_000_000L), 40_000_000L).toInt()
        }
    }
}
