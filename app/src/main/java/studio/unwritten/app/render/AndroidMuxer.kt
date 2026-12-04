package studio.unwritten.app.render

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import studio.unwritten.core.audio.WavReader
import studio.unwritten.core.render.Muxer
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Encodes the final WAV to AAC and joins the video-only segments with it into one MP4, without re-encoding video. */
class AndroidMuxer : Muxer {
    override fun concatAndMux(segments: List<File>, audioWav: File, out: File, fps: Int) {
        val aac = File(out.parentFile, "audio_${System.nanoTime()}.m4a")
        try {
            encodeAac(audioWav, aac)
            join(segments, aac, out, fps)
        } finally { aac.delete() }
    }

    private fun encodeAac(wav: File, out: File) {
        WavReader(wav).use { r ->
            val fmt = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, r.sampleRate, r.channels).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, 192_000)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384)
            }
            val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            codec.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE); codec.start()
            val muxer = MediaMuxer(out.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            var track = -1; var started = false
            val info = MediaCodec.BufferInfo()
            val framesPerChunk = 1024
            val floats = FloatArray(framesPerChunk * r.channels)
            var pos = 0L; var inputDone = false; var outputDone = false
            try {
                while (!outputDone) {
                    if (!inputDone) {
                        val inIdx = codec.dequeueInputBuffer(10_000)
                        if (inIdx >= 0) {
                            val buf = codec.getInputBuffer(inIdx)!!.order(ByteOrder.LITTLE_ENDIAN)
                            buf.clear()
                            val n = r.read(pos, minOf(framesPerChunk, buf.capacity() / (2 * r.channels)), floats)
                            if (n <= 0) {
                                codec.queueInputBuffer(inIdx, 0, 0, pos * 1_000_000L / r.sampleRate, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inputDone = true
                            } else {
                                for (i in 0 until n * r.channels) buf.putShort((floats[i].coerceIn(-1f, 1f) * 32767f).toInt().toShort())
                                codec.queueInputBuffer(inIdx, 0, n * r.channels * 2, pos * 1_000_000L / r.sampleRate, 0)
                                pos += n
                            }
                        }
                    }
                    val outIdx = codec.dequeueOutputBuffer(info, 10_000)
                    when {
                        outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> { track = muxer.addTrack(codec.outputFormat); muxer.start(); started = true }
                        outIdx >= 0 -> {
                            val ob = codec.getOutputBuffer(outIdx)!!
                            if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                            if (info.size > 0 && started) { ob.position(info.offset); ob.limit(info.offset + info.size); muxer.writeSampleData(track, ob, info) }
                            codec.releaseOutputBuffer(outIdx, false)
                            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                        }
                    }
                }
            } finally {
                runCatching { codec.stop() }; codec.release()
                if (started) runCatching { muxer.stop() }
                muxer.release()
            }
        }
    }

    private fun selectTrack(ex: MediaExtractor, prefix: String): Int {
        for (i in 0 until ex.trackCount) if (ex.getTrackFormat(i).getString(MediaFormat.KEY_MIME)!!.startsWith(prefix)) { ex.selectTrack(i); return i }
        error("no $prefix track")
    }

    /** Interleaves video samples (segments, re-timed sequentially) and audio samples by timestamp. */
    private fun join(segments: List<File>, aac: File, out: File, fps: Int) {
        val frameUs = 1_000_000L / fps
        val muxer = MediaMuxer(out.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        val firstEx = MediaExtractor().apply { setDataSource(segments.first().absolutePath) }
        val vTrack = muxer.addTrack(firstEx.getTrackFormat(selectTrack(firstEx, "video/")))
        firstEx.release()
        val aEx = MediaExtractor().apply { setDataSource(aac.absolutePath) }
        val aTrack = muxer.addTrack(aEx.getTrackFormat(selectTrack(aEx, "audio/")))
        muxer.start()
        val buf = ByteBuffer.allocateDirect(4 * 1024 * 1024)
        val info = MediaCodec.BufferInfo()
        var segIdx = 0
        var vEx: MediaExtractor? = MediaExtractor().apply { setDataSource(segments[0].absolutePath); selectTrack(this, "video/") }
        var vBase = 0L; var vLast = -1L; var vNext = 0L
        var aDone = false
        try {
            while (vEx != null || !aDone) {
                val vTime = vEx?.let { vBase + it.sampleTime.coerceAtLeast(0) } ?: Long.MAX_VALUE
                val aTime = if (aDone) Long.MAX_VALUE else aEx.sampleTime
                if (vEx != null && (vTime <= aTime || aDone)) {
                    val n = vEx.readSampleData(buf, 0)
                    if (n < 0) {
                        vEx.release(); segIdx++
                        vBase = vNext
                        vEx = if (segIdx < segments.size) MediaExtractor().apply { setDataSource(segments[segIdx].absolutePath); selectTrack(this, "video/") } else null
                        continue
                    }
                    info.set(0, n, vTime, if (vEx.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                    muxer.writeSampleData(vTrack, buf, info)
                    vLast = vTime; vNext = vLast + frameUs
                    vEx.advance()
                } else {
                    val n = aEx.readSampleData(buf, 0)
                    if (n < 0 || aTime < 0) { aDone = true; continue }
                    info.set(0, n, aTime, 0)
                    muxer.writeSampleData(aTrack, buf, info)
                    aEx.advance()
                }
            }
        } finally {
            vEx?.release(); aEx.release()
            runCatching { muxer.stop() }; muxer.release()
        }
    }
}
