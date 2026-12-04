package studio.unwritten.app.render

import android.graphics.Bitmap
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import studio.unwritten.core.qa.LumaFrame
import studio.unwritten.core.qa.MediaProbe
import studio.unwritten.core.qa.ProbeInfo
import java.io.File
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.log10

/** Inspects exported MP4 files on the device: container metadata, sampled frames and decoded audio levels. */
class AndroidProbe : MediaProbe {
    override fun probe(file: File): ProbeInfo? = runCatching {
        val ex = MediaExtractor(); ex.setDataSource(file.absolutePath)
        var v: MediaFormat? = null; var a: MediaFormat? = null
        for (i in 0 until ex.trackCount) { val f = ex.getTrackFormat(i); val m = f.getString(MediaFormat.KEY_MIME)!!; if (m.startsWith("video/") && v == null) v = f; if (m.startsWith("audio/") && a == null) a = f }
        ex.release()
        val vf = v ?: return@runCatching null
        val mmr = MediaMetadataRetriever(); mmr.setDataSource(file.absolutePath)
        val dur = (mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong() ?: 0L) / 1000.0
        val frames = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT)?.toLongOrNull()
        mmr.release()
        val vDur = if (vf.containsKey(MediaFormat.KEY_DURATION)) vf.getLong(MediaFormat.KEY_DURATION) / 1e6 else dur
        val fps = when { vf.containsKey(MediaFormat.KEY_FRAME_RATE) -> vf.getInteger(MediaFormat.KEY_FRAME_RATE).toDouble(); frames != null && vDur > 0 -> frames / vDur; else -> 0.0 }
        ProbeInfo(dur, vf.getInteger(MediaFormat.KEY_WIDTH), vf.getInteger(MediaFormat.KEY_HEIGHT), fps, vf.getString(MediaFormat.KEY_MIME)!!,
            a?.getString(MediaFormat.KEY_MIME), a?.getInteger(MediaFormat.KEY_SAMPLE_RATE), a?.getInteger(MediaFormat.KEY_CHANNEL_COUNT), vDur,
            a?.takeIf { it.containsKey(MediaFormat.KEY_DURATION) }?.getLong(MediaFormat.KEY_DURATION)?.div(1e6))
    }.getOrNull()

    override fun frames(file: File, timesSec: List<Double>): List<LumaFrame?> {
        val mmr = MediaMetadataRetriever()
        return try {
            mmr.setDataSource(file.absolutePath)
            timesSec.map { t ->
                runCatching {
                    val bmp = mmr.getScaledFrameAtTime((t * 1e6).toLong(), MediaMetadataRetriever.OPTION_CLOSEST, 64, 36) ?: return@runCatching null
                    val sc = if (bmp.width != 64 || bmp.height != 36) Bitmap.createScaledBitmap(bmp, 64, 36, true) else bmp
                    val px = IntArray(64 * 36); sc.getPixels(px, 0, 64, 0, 0, 64, 36)
                    LumaFrame(64, 36, ByteArray(px.size) { i -> val c = px[i]; ((0.299 * ((c shr 16) and 0xFF) + 0.587 * ((c shr 8) and 0xFF) + 0.114 * (c and 0xFF))).toInt().toByte() })
                }.getOrNull()
            }
        } finally { mmr.release() }
    }

    override fun audioLevels(file: File, windowSec: Double): Pair<DoubleArray, Double>? = runCatching {
        val ex = MediaExtractor(); ex.setDataSource(file.absolutePath)
        val ti = (0 until ex.trackCount).first { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)!!.startsWith("audio/") }
        ex.selectTrack(ti)
        val fmt = ex.getTrackFormat(ti)
        val dec = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME)!!)
        dec.configure(fmt, null, null, 0); dec.start()
        val sr = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE); val ch = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        val win = (sr * windowSec).toInt()
        val levels = ArrayList<Double>(); var acc = 0.0; var n = 0; var peak = 0
        val info = MediaCodec.BufferInfo(); var inDone = false; var outDone = false
        while (!outDone) {
            if (!inDone) {
                val ii = dec.dequeueInputBuffer(10_000)
                if (ii >= 0) {
                    val sz = ex.readSampleData(dec.getInputBuffer(ii)!!, 0)
                    if (sz < 0) { dec.queueInputBuffer(ii, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inDone = true }
                    else { dec.queueInputBuffer(ii, 0, sz, ex.sampleTime, 0); ex.advance() }
                }
            }
            val oi = dec.dequeueOutputBuffer(info, 10_000)
            if (oi >= 0) {
                val sb = dec.getOutputBuffer(oi)!!.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                val total = info.size / 2
                var i = 0
                while (i + ch <= total) {
                    var m = 0.0
                    for (c in 0 until ch) { val s = sb.get(i + c).toInt(); peak = maxOf(peak, abs(s)); m += s }
                    m /= ch * 32768.0; acc += m * m; n++
                    if (n == win) { levels += 10 * log10(acc / n + 1e-12); acc = 0.0; n = 0 }
                    i += ch
                }
                dec.releaseOutputBuffer(oi, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outDone = true
            }
        }
        dec.stop(); dec.release(); ex.release()
        levels.toDoubleArray() to 20 * log10(peak / 32768.0 + 1e-12)
    }.getOrNull()
}
