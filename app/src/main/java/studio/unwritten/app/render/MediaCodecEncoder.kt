package studio.unwritten.app.render

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.media.MediaMuxer
import android.view.Surface
import studio.unwritten.core.render.EncoderFactory
import studio.unwritten.core.render.FrameEncoder
import studio.unwritten.core.visual.Canvas2D
import java.io.File

/**
 * Hardware H.264 encoder. Frames are drawn with a hardware-accelerated Canvas directly onto the
 * encoder's input Surface (no CPU pixel copies). Output timestamps are assigned from the frame
 * counter, because Surface timestamps would otherwise follow wall-clock time.
 */
class MediaCodecEncoderFactory(private val fonts: Typefaces) : EncoderFactory {
    override val description: String by lazy { "MediaCodec ${pickEncoderName() ?: "video/avc"} (hardware)" }

    fun pickEncoderName(): String? = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
        .filter { it.isEncoder && it.supportedTypes.any { t -> t.equals(MediaFormat.MIMETYPE_VIDEO_AVC, true) } }
        .sortedByDescending { if (it.isHardwareAccelerated) 1 else 0 }
        .firstOrNull()?.name

    /** Largest supported encode size check, used by the resolution fallback (1080p → 720p → 480p). */
    fun supports(width: Int, height: Int): Boolean = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
        .filter { it.isEncoder && it.supportedTypes.any { t -> t.equals(MediaFormat.MIMETYPE_VIDEO_AVC, true) } }
        .any { info -> runCatching { info.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC).videoCapabilities.isSizeSupported(width, height) }.getOrDefault(false) }

    override fun create(out: File, width: Int, height: Int, fps: Int, bitrate: Int): FrameEncoder = SurfaceEncoder(out, width, height, fps, bitrate, fonts, pickEncoderName())
}

private class SurfaceEncoder(out: File, private val width: Int, private val height: Int, private val fps: Int, private val bitrate: Int, private val fonts: Typefaces, codecName: String?) : FrameEncoder {
    private val codec: MediaCodec = codecName?.let { MediaCodec.createByCodecName(it) } ?: MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
    private lateinit var surface: Surface
    private val muxer = MediaMuxer(out.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    private var track = -1
    private var muxerStarted = false
    private var outFrames = 0L
    private val info = MediaCodec.BufferInfo()
    private var finished = false

    init {
        try { configureAndStart() } catch (e: Throwable) {
            // do not leak the hardware codec or the output file handle when the encoder cannot be set up
            runCatching { codec.release() }; runCatching { muxer.release() }
            throw e
        }
    }

    private fun configureAndStart() {
        val fmt = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
            setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.AVCProfileHigh)
            setInteger(MediaFormat.KEY_LEVEL, MediaCodecInfo.CodecProfileLevel.AVCLevel41)
            setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
            setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR)
        }
        try {
            codec.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        } catch (e: Exception) {
            // Some encoders reject explicit High profile; retry with defaults.
            fmt.removeKey(MediaFormat.KEY_PROFILE); fmt.removeKey(MediaFormat.KEY_LEVEL)
            codec.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        }
        surface = codec.createInputSurface()
        codec.start()
    }

    override fun drawFrame(frameIndex: Long, draw: (Canvas2D) -> Unit) {
        val canvas = surface.lockHardwareCanvas()
        try { draw(AndroidCanvas2D(canvas, width, height, fonts)) } finally { surface.unlockCanvasAndPost(canvas) }
        drain(false)
    }

    private fun drain(endOfStream: Boolean) {
        if (endOfStream) codec.signalEndOfInputStream()
        var idleWaits = 0
        while (true) {
            val idx = codec.dequeueOutputBuffer(info, if (endOfStream) 10_000 else 0)
            if (idx >= 0 || idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) idleWaits = 0
            when {
                idx == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                    if (!endOfStream) return
                    // Some vendor encoders never signal end-of-stream; 10 s without any output is treated as a failure
                    // (the pipeline then retries the render at a lower resolution) instead of hanging forever.
                    if (++idleWaits >= 1000) throw IllegalStateException("The video encoder stopped responding while finishing the file")
                }
                idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> { check(!muxerStarted) { "format changed twice" }; track = muxer.addTrack(codec.outputFormat); muxer.start(); muxerStarted = true }
                idx >= 0 -> {
                    val buf = codec.getOutputBuffer(idx)!!
                    if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                    if (info.size > 0 && muxerStarted) {
                        info.presentationTimeUs = outFrames * 1_000_000L / fps
                        outFrames++
                        buf.position(info.offset); buf.limit(info.offset + info.size)
                        muxer.writeSampleData(track, buf, info)
                    }
                    codec.releaseOutputBuffer(idx, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                }
            }
        }
    }

    override fun finish() {
        drain(true)
        finished = true
        check(outFrames > 0) { "encoder produced no frames" }
    }

    override fun close() {
        runCatching { codec.stop() }; runCatching { codec.release() }; runCatching { surface.release() }
        if (muxerStarted) runCatching { muxer.stop() }
        runCatching { muxer.release() }
    }
}
