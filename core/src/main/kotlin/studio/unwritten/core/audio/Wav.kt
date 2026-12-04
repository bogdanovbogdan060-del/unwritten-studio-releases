package studio.unwritten.core.audio

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

/** Short in-memory mono clip (a sentence of narration, a sound effect). */
class PcmClip(val samples: FloatArray, val sampleRate: Int) {
    val durationSec get() = samples.size.toDouble() / sampleRate
}

/** Streaming 16-bit PCM WAV writer; the header is patched on close so partial files are detectable. */
class WavWriter(val file: File, val sampleRate: Int, val channels: Int) : AutoCloseable {
    private val raf = RandomAccessFile(file, "rw").apply { setLength(0); write(ByteArray(44)) }
    private var dataBytes = 0L
    private val buf = ByteBuffer.allocate(64 * 1024).order(ByteOrder.LITTLE_ENDIAN)
    var framesWritten = 0L; private set

    /** [interleaved] contains frames*channels samples in -1..1. */
    fun write(interleaved: FloatArray, count: Int = interleaved.size) {
        var i = 0
        while (i < count) {
            if (buf.remaining() < 2) flushBuf()
            val v = (interleaved[i].coerceIn(-1f, 1f) * 32767f).roundToInt()
            buf.putShort(v.toShort())
            i++
        }
        framesWritten += count / channels
    }

    private fun flushBuf() {
        raf.write(buf.array(), 0, buf.position()); dataBytes += buf.position(); buf.clear()
    }

    override fun close() {
        flushBuf()
        val h = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        h.put("RIFF".toByteArray()); h.putInt((36 + dataBytes).toInt()); h.put("WAVE".toByteArray())
        h.put("fmt ".toByteArray()); h.putInt(16); h.putShort(1); h.putShort(channels.toShort()); h.putInt(sampleRate)
        h.putInt(sampleRate * channels * 2); h.putShort((channels * 2).toShort()); h.putShort(16)
        h.put("data".toByteArray()); h.putInt(dataBytes.toInt())
        raf.seek(0); raf.write(h.array()); raf.close()
    }
}

/** Random-access reader for 16-bit PCM WAV files (mono or stereo). */
class WavReader(file: File) : AutoCloseable {
    private val raf = RandomAccessFile(file, "r")
    val sampleRate: Int
    val channels: Int
    private val dataOffset: Long
    val frames: Long

    init {
        val hdr = ByteArray(12); raf.readFully(hdr)
        require(String(hdr, 0, 4) == "RIFF" && String(hdr, 8, 4) == "WAVE") { "Not a WAV file: ${file.name}" }
        var sr = 0; var ch = 0; var bits = 0; var off = -1L; var len = 0L
        while (raf.filePointer < raf.length()) {
            val ck = ByteArray(8); raf.readFully(ck)
            val id = String(ck, 0, 4); val size = ByteBuffer.wrap(ck, 4, 4).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xffffffffL
            if (id == "fmt ") {
                val f = ByteArray(size.toInt()); raf.readFully(f)
                val bb = ByteBuffer.wrap(f).order(ByteOrder.LITTLE_ENDIAN)
                val fmt = bb.short.toInt(); ch = bb.short.toInt(); sr = bb.int; bb.int; bb.short; bits = bb.short.toInt()
                require(fmt == 1 && bits == 16) { "Only 16-bit PCM WAV supported (format=$fmt bits=$bits)" }
            } else if (id == "data") {
                off = raf.filePointer; len = if (size == 0L || off + size > raf.length()) raf.length() - off else size; break
            } else raf.seek(raf.filePointer + size + (size and 1))
        }
        require(off > 0 && sr > 0) { "WAV without data/fmt chunk" }
        sampleRate = sr; channels = ch; dataOffset = off; frames = len / (2 * ch)
    }

    val durationSec get() = frames.toDouble() / sampleRate

    /** Reads [count] frames from [startFrame] into [out] (interleaved floats). Returns frames read. */
    fun read(startFrame: Long, count: Int, out: FloatArray): Int {
        if (startFrame >= frames || startFrame < 0) return 0
        val n = minOf(count.toLong(), frames - startFrame).toInt()
        val bytes = ByteArray(n * channels * 2)
        raf.seek(dataOffset + startFrame * channels * 2); raf.readFully(bytes)
        val sb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        for (i in 0 until n * channels) out[i] = sb.get(i) / 32768f
        return n
    }

    fun readAllMono(): PcmClip {
        val out = FloatArray((frames * channels).toInt()); read(0, frames.toInt(), out)
        val mono = if (channels == 1) out else FloatArray(frames.toInt()) { i -> (out[i * 2] + out[i * 2 + 1]) / 2f }
        return PcmClip(mono, sampleRate)
    }

    override fun close() = raf.close()
}

object Resampler {
    /** Windowed-sinc resampler (16 taps, Blackman), adequate for speech at 22.05/24 kHz → 48 kHz. */
    fun resample(input: FloatArray, from: Int, to: Int): FloatArray {
        if (from == to) return input.copyOf()
        val ratio = to.toDouble() / from
        val outLen = (input.size * ratio).toInt()
        val out = FloatArray(outLen)
        val taps = 8
        val cutoff = minOf(1.0, ratio)
        for (i in 0 until outLen) {
            val x = i / ratio
            val center = x.toInt()
            var acc = 0.0; var wsum = 0.0
            for (k in center - taps + 1..center + taps) {
                if (k < 0 || k >= input.size) continue
                val t = x - k
                val sinc = if (t == 0.0) 1.0 else Math.sin(Math.PI * t * cutoff) / (Math.PI * t * cutoff)
                val wpos = (t + taps) / (2.0 * taps)
                val win = if (wpos < 0 || wpos > 1) 0.0 else 0.42 - 0.5 * Math.cos(2 * Math.PI * wpos) + 0.08 * Math.cos(4 * Math.PI * wpos)
                val w = sinc * win
                acc += input[k] * w; wsum += w
            }
            out[i] = if (wsum != 0.0) (acc / wsum).toFloat() else 0f
        }
        return out
    }
}
