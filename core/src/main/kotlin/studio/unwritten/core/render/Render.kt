package studio.unwritten.core.render

import kotlinx.serialization.Serializable
import studio.unwritten.core.model.*
import studio.unwritten.core.util.StudioJson
import studio.unwritten.core.visual.Canvas2D
import java.io.File

/** Hardware (MediaCodec) or software (ffmpeg/x264) H.264 encoder fed by Canvas2D frames. */
interface FrameEncoder : AutoCloseable {
    fun drawFrame(frameIndex: Long, draw: (Canvas2D) -> Unit)
    /** Finalises the file. Must throw if the output is not a valid stream. */
    fun finish()
}

interface EncoderFactory {
    val description: String
    fun create(out: File, width: Int, height: Int, fps: Int, bitrate: Int): FrameEncoder
}

/** Concatenates video-only segments and muxes them with the final stereo WAV into an MP4 (AAC audio). */
interface Muxer {
    fun concatAndMux(segments: List<File>, audioWav: File, out: File, fps: Int)
}

@Serializable
data class RenderCheckpoint(val specHash: String, val segmentSec: Int, val completed: List<Int>, val totalSegments: Int)

data class RenderJob(
    val workDir: File, val output: File, val width: Int, val height: Int, val fps: Int, val bitrate: Int,
    val durationSec: Double, val audioWav: File, val specHash: String, val segmentSec: Int = 30,
)

/**
 * Segmented renderer: the film is rendered in short segments, each committed atomically and recorded
 * in a checkpoint, so a crash, thermal pause or process death only loses the current segment.
 */
class SegmentedRenderer(
    private val encoders: EncoderFactory,
    private val muxer: Muxer,
    /** Called between segments; may suspend (thermal/battery pause) or throw to abort. */
    private val beforeSegment: suspend (Int, Int) -> Unit = { _, _ -> },
) {
    suspend fun render(job: RenderJob, drawAt: (Canvas2D, Double) -> Unit, progress: (String) -> Unit): File {
        job.workDir.mkdirs()
        val cpFile = File(job.workDir, "render_checkpoint.json")
        val totalFrames = Math.round(job.durationSec * job.fps)
        val framesPerSeg = job.segmentSec.toLong() * job.fps
        val nSeg = ((totalFrames + framesPerSeg - 1) / framesPerSeg).toInt()
        var cp = runCatching { StudioJson.decodeFromString(RenderCheckpoint.serializer(), cpFile.readText()) }.getOrNull()
        if (cp == null || cp.specHash != job.specHash || cp.segmentSec != job.segmentSec || cp.totalSegments != nSeg) {
            job.workDir.listFiles { f -> f.name.startsWith("seg_") }?.forEach { it.delete() }
            cp = RenderCheckpoint(job.specHash, job.segmentSec, emptyList(), nSeg)
            cpFile.writeText(StudioJson.encodeToString(RenderCheckpoint.serializer(), cp))
        }
        for (i in 0 until nSeg) {
            val seg = File(job.workDir, "seg_%04d.mp4".format(i))
            if (i in cp!!.completed && seg.exists() && seg.length() > 0) continue
            beforeSegment(i, nSeg)
            val first = i * framesPerSeg; val last = minOf(totalFrames, first + framesPerSeg)
            val tmp = File(job.workDir, "seg_%04d.tmp.mp4".format(i))
            tmp.delete()
            val t0 = System.nanoTime()
            try {
                encoders.create(tmp, job.width, job.height, job.fps, job.bitrate).use { enc ->
                    for (f in first until last) {
                        val t = f.toDouble() / job.fps
                        enc.drawFrame(f - first) { c -> drawAt(c, t) }
                        if ((f - first) % (job.fps * 5) == 0L) progress("Rendering segment ${i + 1}/$nSeg · frame ${f + 1}/$totalFrames")
                    }
                    enc.finish()
                }
            } catch (e: Exception) {
                tmp.delete()
                if (e is kotlinx.coroutines.CancellationException) throw e
                throw ProductionException(ProductionError(ErrorCodes.RENDER_ENCODER, Stage.RENDER, "Video encoder failed on segment ${i + 1} of $nSeg.", true, e.toString()), e)
            }
            if (!tmp.exists() || tmp.length() < 1024) throw ProductionException(ProductionError(ErrorCodes.RENDER_ENCODER, Stage.RENDER, "Segment ${i + 1} produced no video data.", true))
            seg.delete(); tmp.renameTo(seg)
            cp = cp.copy(completed = (cp.completed + i).distinct().sorted())
            cpFile.writeText(StudioJson.encodeToString(RenderCheckpoint.serializer(), cp))
            val fps = (last - first) / ((System.nanoTime() - t0) / 1e9)
            progress("Segment ${i + 1}/$nSeg committed (%.1f fps)".format(fps))
        }
        progress("Muxing audio and video")
        val segments = (0 until nSeg).map { File(job.workDir, "seg_%04d.mp4".format(it)) }
        val tmpOut = File(job.output.parentFile, job.output.name + ".part")
        try { muxer.concatAndMux(segments, job.audioWav, tmpOut, job.fps) } catch (e: Exception) {
            tmpOut.delete()
            throw ProductionException(ProductionError(ErrorCodes.RENDER_MUX, Stage.RENDER, "Could not combine video segments with the soundtrack.", true, e.toString()), e)
        }
        if (!tmpOut.exists() || tmpOut.length() < 4096) throw ProductionException(ProductionError(ErrorCodes.RENDER_OUTPUT_INVALID, Stage.RENDER, "The final MP4 is missing or empty.", true))
        job.output.delete(); tmpOut.renameTo(job.output)
        return job.output
    }

    /** Forget segments overlapping [fromSec, toSec] so they are re-rendered (used by QA repair). */
    fun invalidate(workDir: File, fromSec: Double, toSec: Double) {
        val cpFile = File(workDir, "render_checkpoint.json")
        val cp = runCatching { StudioJson.decodeFromString(RenderCheckpoint.serializer(), cpFile.readText()) }.getOrNull() ?: return
        val bad = (0 until cp.totalSegments).filter { i -> val a = i * cp.segmentSec; val b = a + cp.segmentSec; b > fromSec && a < toSec }
        bad.forEach { File(workDir, "seg_%04d.mp4".format(it)).delete() }
        cpFile.writeText(StudioJson.encodeToString(RenderCheckpoint.serializer(), cp.copy(completed = cp.completed - bad.toSet())))
    }
}
