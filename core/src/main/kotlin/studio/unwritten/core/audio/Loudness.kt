package studio.unwritten.core.audio

import kotlin.math.log10
import kotlin.math.pow

/**
 * ITU-R BS.1770-4 / EBU R128 integrated loudness meter (streaming).
 * K-weighting biquads are designed for the given sample rate via bilinear transform.
 */
class LoudnessMeter(private val sampleRate: Int, private val channels: Int) {
    private val stage1 = Array(channels) { Biquad.highShelfK(sampleRate) }
    private val stage2 = Array(channels) { Biquad.highPassK(sampleRate) }
    private val subBlock = sampleRate / 10 // 100 ms
    private var acc = 0.0
    private var accN = 0
    private val subEnergies = ArrayList<Double>()
    var peak = 0f; private set

    fun process(interleaved: FloatArray, frames: Int) {
        for (f in 0 until frames) {
            var e = 0.0
            for (c in 0 until channels) {
                val x = interleaved[f * channels + c]
                if (kotlin.math.abs(x) > peak) peak = kotlin.math.abs(x)
                val y = stage2[c].process(stage1[c].process(x.toDouble()))
                e += y * y
            }
            acc += e; accN++
            if (accN == subBlock) { subEnergies += acc / accN; acc = 0.0; accN = 0 }
        }
    }

    /** Integrated loudness in LUFS (gated), or -70 when silent. */
    fun integrated(): Double {
        if (subEnergies.size < 4) return -70.0
        val blocks = (0..subEnergies.size - 4).map { i -> (subEnergies[i] + subEnergies[i + 1] + subEnergies[i + 2] + subEnergies[i + 3]) / 4 }
        fun lufs(e: Double) = -0.691 + 10 * log10(e.coerceAtLeast(1e-12))
        val abs = blocks.filter { lufs(it) > -70 }
        if (abs.isEmpty()) return -70.0
        val rel = lufs(abs.average()) - 10
        val gated = abs.filter { lufs(it) > rel }
        return if (gated.isEmpty()) -70.0 else lufs(gated.average())
    }

    /** Short-term (3 s) loudness series at 100 ms resolution, used by QA to find silent gaps. */
    fun momentarySeries(): DoubleArray = DoubleArray(maxOf(0, subEnergies.size - 3)) { i ->
        -0.691 + 10 * log10(((subEnergies[i] + subEnergies[i + 1] + subEnergies[i + 2] + subEnergies[i + 3]) / 4).coerceAtLeast(1e-12))
    }
}

class Biquad(private val b0: Double, private val b1: Double, private val b2: Double, private val a1: Double, private val a2: Double) {
    private var z1 = 0.0; private var z2 = 0.0
    fun process(x: Double): Double { val y = b0 * x + z1; z1 = b1 * x - a1 * y + z2; z2 = b2 * x - a2 * y; return y }
    fun reset() { z1 = 0.0; z2 = 0.0 }

    companion object {
        fun highShelfK(fs: Int): Biquad {
            val f0 = 1681.974450955533; val g = 3.999843853973347; val q = 0.7071752369554196
            val k = Math.tan(Math.PI * f0 / fs); val vh = 10.0.pow(g / 20); val vb = vh.pow(0.4996667741545416)
            val a0 = 1 + k / q + k * k
            return Biquad((vh + vb * k / q + k * k) / a0, 2 * (k * k - vh) / a0, (vh - vb * k / q + k * k) / a0, 2 * (k * k - 1) / a0, (1 - k / q + k * k) / a0)
        }
        fun highPassK(fs: Int): Biquad {
            val f0 = 38.13547087602444; val q = 0.5003270373238773
            val k = Math.tan(Math.PI * f0 / fs); val a0 = 1 + k / q + k * k
            return Biquad(1.0, -2.0, 1.0, 2 * (k * k - 1) / a0, (1 - k / q + k * k) / a0)
        }
        fun lowPass(fs: Int, f0: Double, q: Double = 0.707): Biquad {
            val w = 2 * Math.PI * f0 / fs; val alpha = Math.sin(w) / (2 * q); val cw = Math.cos(w); val a0 = 1 + alpha
            return Biquad((1 - cw) / 2 / a0, (1 - cw) / a0, (1 - cw) / 2 / a0, -2 * cw / a0, (1 - alpha) / a0)
        }
        fun bandPass(fs: Int, f0: Double, q: Double): Biquad {
            val w = 2 * Math.PI * f0 / fs; val alpha = Math.sin(w) / (2 * q); val cw = Math.cos(w); val a0 = 1 + alpha
            return Biquad(alpha / a0, 0.0, -alpha / a0, -2 * cw / a0, (1 - alpha) / a0)
        }
        fun highPass(fs: Int, f0: Double, q: Double = 0.707): Biquad {
            val w = 2 * Math.PI * f0 / fs; val alpha = Math.sin(w) / (2 * q); val cw = Math.cos(w); val a0 = 1 + alpha
            return Biquad((1 + cw) / 2 / a0, -(1 + cw) / a0, (1 + cw) / 2 / a0, -2 * cw / a0, (1 - alpha) / a0)
        }
    }
}

fun dbToGain(db: Double) = 10.0.pow(db / 20.0)
fun gainToDb(g: Double) = 20 * log10(g.coerceAtLeast(1e-9))
