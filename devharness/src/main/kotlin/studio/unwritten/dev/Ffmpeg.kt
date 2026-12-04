package studio.unwritten.dev

import kotlinx.serialization.json.*
import studio.unwritten.core.qa.LumaFrame
import studio.unwritten.core.qa.MediaProbe
import studio.unwritten.core.qa.ProbeInfo
import studio.unwritten.core.render.EncoderFactory
import studio.unwritten.core.render.FrameEncoder
import studio.unwritten.core.render.Muxer
import studio.unwritten.core.visual.Canvas2D
import java.awt.image.BufferedImage
import java.awt.image.DataBufferByte
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.File
import java.io.EOFException
import kotlin.math.log10
import kotlin.math.sqrt

private fun run(vararg cmd: String): String {
    val p = ProcessBuilder(*cmd).redirectErrorStream(true).start()
    val out = p.inputStream.bufferedReader().readText()
    check(p.waitFor() == 0) { "${cmd.take(3).joinToString(" ")} failed: ${out.takeLast(800)}" }
    return out
}

/** Software H.264 encoder (x264 via ffmpeg) — the harness counterpart of the Android MediaCodec encoder. */
class FfmpegEncoderFactory(private val preset: String = "veryfast", private val threads: Int = 0) : EncoderFactory {
    override val description = "ffmpeg/libx264 ($preset, software — harness only)"
    override fun create(out: File, width: Int, height: Int, fps: Int, bitrate: Int): FrameEncoder = object : FrameEncoder {
        val img = BufferedImage(width, height, BufferedImage.TYPE_3BYTE_BGR)
        val bytes = (img.raster.dataBuffer as DataBufferByte).data
        val proc = ProcessBuilder("ffmpeg", "-hide_banner", "-loglevel", "error", "-y", "-f", "rawvideo", "-pix_fmt", "bgr24", "-s", "${width}x$height", "-r", "$fps", "-i", "-",
            "-c:v", "libx264", "-preset", preset, "-b:v", "$bitrate", "-maxrate", "${bitrate * 3 / 2}", "-bufsize", "${bitrate * 2}", "-pix_fmt", "yuv420p", "-profile:v", "high",
            "-g", "${fps * 2}", "-threads", "$threads", "-movflags", "+faststart", "-f", "mp4", out.absolutePath).redirectErrorStream(true).start()
        val stdin = BufferedOutputStream(proc.outputStream, 1 shl 22)
        val errDrain = Thread { proc.inputStream.copyTo(java.io.OutputStream.nullOutputStream()) }.apply { isDaemon = true; start() }
        override fun drawFrame(frameIndex: Long, draw: (Canvas2D) -> Unit) {
            val c = AwtCanvas(img); draw(c); c.dispose()
            stdin.write(bytes)
        }
        override fun finish() { stdin.close(); check(proc.waitFor() == 0) { "x264 encoder exited with ${proc.exitValue()}" }; errDrain.join(2000) }
        override fun close() { runCatching { stdin.close() }; if (proc.isAlive) proc.destroy() }
    }
}

class FfmpegMuxer : Muxer {
    override fun concatAndMux(segments: List<File>, audioWav: File, out: File, fps: Int) {
        val list = File(out.parentFile, "concat_${System.nanoTime()}.txt")
        list.writeText(segments.joinToString("\n") { "file '${it.absolutePath}'" })
        try {
            run("ffmpeg", "-hide_banner", "-loglevel", "error", "-y", "-f", "concat", "-safe", "0", "-i", list.absolutePath, "-i", audioWav.absolutePath,
                "-map", "0:v:0", "-map", "1:a:0", "-c:v", "copy", "-c:a", "aac", "-b:a", "192k", "-movflags", "+faststart", "-f", "mp4", out.absolutePath)
        } finally { list.delete() }
    }
}

class FfmpegProbe : MediaProbe {
    override fun probe(file: File): ProbeInfo? = runCatching {
        val js = Json.parseToJsonElement(run("ffprobe", "-v", "error", "-print_format", "json", "-show_streams", "-show_format", file.absolutePath)).jsonObject
        val streams = js["streams"]!!.jsonArray.map { it.jsonObject }
        val v = streams.first { it["codec_type"]!!.jsonPrimitive.content == "video" }
        val a = streams.firstOrNull { it["codec_type"]!!.jsonPrimitive.content == "audio" }
        val fr = v["avg_frame_rate"]!!.jsonPrimitive.content.split('/').let { it[0].toDouble() / it[1].toDouble() }
        ProbeInfo(js["format"]!!.jsonObject["duration"]!!.jsonPrimitive.double, v["width"]!!.jsonPrimitive.int, v["height"]!!.jsonPrimitive.int, fr,
            v["codec_name"]!!.jsonPrimitive.content, a?.get("codec_name")?.jsonPrimitive?.content, a?.get("sample_rate")?.jsonPrimitive?.content?.toInt(), a?.get("channels")?.jsonPrimitive?.int,
            v["duration"]?.jsonPrimitive?.double ?: 0.0, a?.get("duration")?.jsonPrimitive?.double)
    }.getOrNull()

    override fun frames(file: File, timesSec: List<Double>): List<LumaFrame?> {
        if (timesSec.isEmpty()) return emptyList()
        val w = 64; val h = 36
        val step = if (timesSec.size > 1) timesSec[1] - timesSec[0] else 1.0
        val p = ProcessBuilder("ffmpeg", "-hide_banner", "-loglevel", "error", "-ss", "%.3f".format(timesSec[0]), "-i", file.absolutePath,
            "-vf", "fps=1/%.4f,scale=$w:$h,format=gray".format(step), "-f", "rawvideo", "-").start()
        Thread { p.errorStream.readAllBytes() }.start()
        val inp = DataInputStream(p.inputStream.buffered())
        val out = ArrayList<LumaFrame?>()
        try { while (out.size < timesSec.size) { val b = ByteArray(w * h); inp.readFully(b); out += LumaFrame(w, h, b) } } catch (_: EOFException) {}
        p.waitFor()
        while (out.size < timesSec.size) out += null
        return out
    }

    override fun audioLevels(file: File, windowSec: Double): Pair<DoubleArray, Double>? = runCatching {
        val sr = 48000
        val p = ProcessBuilder("ffmpeg", "-hide_banner", "-loglevel", "error", "-i", file.absolutePath, "-vn", "-ac", "2", "-ar", "$sr", "-f", "s16le", "-").start()
        Thread { p.errorStream.readAllBytes() }.start()
        val inp = p.inputStream.buffered(1 shl 20)
        val win = (sr * windowSec).toInt()
        val levels = ArrayList<Double>()
        var peak = 0; var acc = 0.0; var n = 0
        val buf = ByteArray(1 shl 16)
        var carry = 0
        while (true) {
            val r = inp.read(buf, carry, buf.size - carry); if (r <= 0) break
            val total = carry + r
            val usable = total - total % 4
            var i = 0
            while (i < usable) {
                val ls = ((buf[i].toInt() and 0xFF) or (buf[i + 1].toInt() shl 8)).toShort().toInt()
                val rs = ((buf[i + 2].toInt() and 0xFF) or (buf[i + 3].toInt() shl 8)).toShort().toInt()
                peak = maxOf(peak, kotlin.math.abs(ls), kotlin.math.abs(rs))
                val m = (ls + rs) / 65536.0; acc += m * m; n++
                if (n == win) { levels += 10 * log10(acc / n + 1e-12); acc = 0.0; n = 0 }
                i += 4
            }
            carry = total - usable
            for (k in 0 until carry) buf[k] = buf[usable + k]
        }
        p.waitFor()
        levels.toDoubleArray() to 20 * log10(peak / 32768.0 + 1e-12)
    }.getOrNull()
}
