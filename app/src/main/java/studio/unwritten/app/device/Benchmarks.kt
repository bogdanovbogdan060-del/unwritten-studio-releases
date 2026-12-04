package studio.unwritten.app.device

import android.content.Context
import kotlinx.serialization.Serializable
import studio.unwritten.app.render.AndroidRasterizer
import studio.unwritten.app.render.MediaCodecEncoderFactory
import studio.unwritten.app.render.Typefaces
import studio.unwritten.core.character.CharacterRenderer
import studio.unwritten.core.llm.LlmEngine
import studio.unwritten.core.llm.LlmMessage
import studio.unwritten.core.llm.LlmRequest
import studio.unwritten.core.model.*
import studio.unwritten.core.narration.TtsEngine
import studio.unwritten.core.visual.SceneRenderer
import java.io.File

@Serializable
data class BenchmarkResult(
    val name: String, val value: Double, val unit: String, val detail: String,
    val batteryBefore: Int, val batteryAfter: Int, val thermalBefore: String, val thermalAfter: String, val availRamMbAfter: Long, val at: Long = System.currentTimeMillis(),
)

/** On-device measurements recorded in the model compatibility report (never estimated). */
class Benchmarks(private val context: Context, private val governor: AndroidGovernor) {
    private inline fun measure(name: String, unit: String, block: () -> Pair<Double, String>): BenchmarkResult {
        val a = governor.snapshot()
        val (v, d) = block()
        val b = governor.snapshot()
        return BenchmarkResult(name, v, unit, d, a.batteryPercent, b.batteryPercent, a.thermal.name, b.thermal.name, b.availableRamMb)
    }

    suspend fun llm(engine: LlmEngine): BenchmarkResult {
        val a = governor.snapshot()
        val r = engine.generate(LlmRequest("benchmark", listOf(LlmMessage(LlmMessage.Role.USER, "Write three sentences about the history of the stock market.")), maxTokens = 160, temperature = 0.7f))
        val b = governor.snapshot()
        return BenchmarkResult("LLM generation (${engine.info.modelName})", r.tokensPerSecond, "tokens/s", "${r.completionTokens} tokens in ${r.millis} ms, prompt ${r.promptTokens} tokens",
            a.batteryPercent, b.batteryPercent, a.thermal.name, b.thermal.name, b.availableRamMb)
    }

    suspend fun tts(engine: TtsEngine, voice: String, lang: Language): BenchmarkResult {
        val a = governor.snapshot(); val t0 = System.nanoTime()
        val clip = engine.synthesize("Enron filed for bankruptcy protection in December two thousand and one, in New York.", voice, 0.95, lang)
        val sec = (System.nanoTime() - t0) / 1e9
        val b = governor.snapshot()
        return BenchmarkResult("TTS real-time factor (${engine.info.engine})", sec / clip.durationSec, "× real time", "%.2f s audio in %.2f s".format(clip.durationSec, sec),
            a.batteryPercent, b.batteryPercent, a.thermal.name, b.thermal.name, b.availableRamMb)
    }

    /** Encodes 10 s of real UNWRITTEN graphics at the given resolution through the hardware encoder. */
    fun render(width: Int, height: Int, fps: Int = 30): BenchmarkResult = measure("Render + H.264 encode ${width}x$height", "fps") {
        val fonts = Typefaces(context)
        val out = File(context.cacheDir, "bench.mp4")
        val renderer = CharacterRenderer()
        val frames = fps * 10
        val t0 = System.nanoTime()
        MediaCodecEncoderFactory(fonts).create(out, width, height, fps, 8_000_000).use { enc ->
            for (f in 0 until frames) enc.drawFrame(f.toLong()) { c ->
                val t = f.toDouble() / fps
                c.save(); c.scale(width / 1920f, height / 1080f)
                SceneRenderer.studioBackground(c, t, 1, grid = true)
                renderer.draw(c, CharacterPose.PRESENTING, CharacterExpression.KNOWING, CharacterFraming.FULL_BODY, t, 0.8f, 1300f)
                c.restore()
            }
            enc.finish()
        }
        val sec = (System.nanoTime() - t0) / 1e9
        val size = out.length(); out.delete()
        frames / sec to "$frames frames in %.1f s, ${size / 1024} KiB".format(sec)
    }

    fun thumbnailRaster(): BenchmarkResult = measure("Offscreen raster 1280x720", "ms") {
        val t0 = System.nanoTime()
        AndroidRasterizer(Typefaces(context)).render(1280, 720) { c -> c.scale(1280 / 1920f, 720 / 1080f); SceneRenderer.studioBackground(c, 0.0, 1, true) }
        (System.nanoTime() - t0) / 1e6 to "single frame"
    }
}
