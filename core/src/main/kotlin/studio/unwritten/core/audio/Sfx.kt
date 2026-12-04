package studio.unwritten.core.audio

import kotlinx.serialization.Serializable
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin
import kotlin.random.Random

@Serializable
enum class SfxKind { WHOOSH, IMPACT, RISER, TICK, PAPER, SHIMMER }

@Serializable
data class SfxCue(val timeSec: Double, val kind: SfxKind, val gainDb: Double = -12.0)

/** Synthesized sound effects — original, deterministic, license-free. */
object SfxSynth {
    fun make(kind: SfxKind, sr: Int, seed: Int = 7): PcmClip {
        val rnd = Random(seed)
        fun noise() = rnd.nextDouble() * 2 - 1
        return when (kind) {
            SfxKind.WHOOSH -> {
                // time-varying state-variable band-pass sweeping up then down
                val n = (0.7 * sr).toInt(); val out = FloatArray(n)
                var low = 0.0; var band = 0.0
                for (i in 0 until n) {
                    val t = i.toDouble() / n
                    val fc = 250.0 + 3800 * sin(PI * t)
                    val f = 2 * sin(PI * fc / sr); val q = 0.9
                    low += f * band; val high = noise() - low - q * band; band += f * high
                    out[i] = (band * sin(PI * t).let { it * it } * 1.4).toFloat()
                }
                PcmClip(out, sr)
            }
            SfxKind.IMPACT -> {
                val n = (1.6 * sr).toInt(); val out = FloatArray(n); var ph = 0.0
                val lp = Biquad.lowPass(sr, 1800.0)
                for (i in 0 until n) {
                    val t = i.toDouble() / sr
                    ph += (38 + 70 * exp(-t * 9)) / sr
                    val body = sin(2 * PI * ph) * exp(-t * 2.4)
                    val crack = lp.process(noise()) * exp(-t * 28) * 0.8
                    out[i] = ((body * 0.9 + crack) * 0.9).toFloat()
                }
                PcmClip(out, sr)
            }
            SfxKind.RISER -> {
                val n = (2.2 * sr).toInt(); val out = FloatArray(n); var ph = 0.0
                val hp = Biquad.highPass(sr, 900.0)
                for (i in 0 until n) {
                    val t = i.toDouble() / n
                    ph += (110 + 660 * t * t) / sr
                    val env = t * t * (if (t > 0.95) (1 - t) / 0.05 else 1.0)
                    out[i] = ((sin(2 * PI * ph) * 0.35 + hp.process(noise()) * 0.5) * env).toFloat()
                }
                PcmClip(out, sr)
            }
            SfxKind.TICK -> {
                val n = (0.05 * sr).toInt(); val out = FloatArray(n); val hp = Biquad.highPass(sr, 2500.0)
                for (i in 0 until n) out[i] = (hp.process(noise()) * exp(-i.toDouble() / sr * 140) + sin(2 * PI * 2200 * i / sr) * exp(-i.toDouble() / sr * 90) * 0.4).toFloat()
                PcmClip(out, sr)
            }
            SfxKind.PAPER -> {
                val n = (0.45 * sr).toInt(); val out = FloatArray(n); val bp = Biquad.bandPass(sr, 3200.0, 0.7)
                for (i in 0 until n) {
                    val t = i.toDouble() / n
                    val grain = if (rnd.nextDouble() < 0.02) 1.0 else 0.25
                    out[i] = (bp.process(noise()) * grain * sin(PI * t) * 1.2).toFloat()
                }
                PcmClip(out, sr)
            }
            SfxKind.SHIMMER -> {
                val n = (1.8 * sr).toInt(); val out = FloatArray(n)
                val freqs = doubleArrayOf(1318.5, 1760.0, 1975.5, 2637.0)
                for (i in 0 until n) {
                    val t = i.toDouble() / sr
                    var x = 0.0
                    freqs.forEachIndexed { k, f -> val st = k * 0.08; if (t > st) x += sin(2 * PI * f * (t - st)) * exp(-(t - st) * 2.5) }
                    out[i] = (x * 0.18 * minOf(1.0, t / 0.01)).toFloat()
                }
                PcmClip(out, sr)
            }
        }
    }

}
