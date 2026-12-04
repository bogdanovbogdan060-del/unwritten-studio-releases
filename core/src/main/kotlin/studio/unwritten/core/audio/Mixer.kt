package studio.unwritten.core.audio

import kotlinx.serialization.Serializable
import java.io.File
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.sqrt

@Serializable
data class MixReport(
    val durationSec: Double, val integratedLufs: Double, val samplePeakDbfs: Double,
    val narrationLufs: Double, val musicUnderSpeechDb: Double, val limiterMaxReductionDb: Double,
    val clippedSamples: Long, val speechCoverage: Double,
)

data class MixPlan(
    val durationSec: Double,
    val narration: File?,
    val music: List<MusicCue>,
    val sfx: List<SfxCue>,
    val musicEnabled: Boolean = true,
    val sfxEnabled: Boolean = true,
    val targetLufs: Double = -14.0,
    /** Music level relative to narration when speech is present (documentary norm: well under the voice). */
    val musicUnderSpeechDb: Double = -21.0,
    val musicInGapsDb: Double = -13.0,
    val seed: Long = 1,
)

/**
 * Two-pass streaming mixer: pass 1 measures narration/music loudness and builds the speech envelope;
 * pass 2 mixes with sidechain ducking, normalises to the target loudness and peak-limits to -1 dBFS.
 */
class Mixer(private val sr: Int = 48000) {
    private val block = 4800

    fun mix(plan: MixPlan, out: File, progress: (String) -> Unit = {}): MixReport {
        val total = (plan.durationSec * sr).toLong()
        val narr = plan.narration?.let { WavReader(it) }
        try {
            require(narr == null || narr.sampleRate == sr) { "Narration must be ${sr}Hz (is ${narr?.sampleRate})" }
            progress("Analysing narration and score")
            // ---- pass 1: speech envelope + loudness of stems
            val envRate = 100
            val env = FloatArray((plan.durationSec * envRate).toInt() + 2)
            val narrMeter = LoudnessMeter(sr, 1)
            val musicMeter = LoudnessMeter(sr, 2)
            val nb = FloatArray(block); val mb = FloatArray(block * 2)
            val music = if (plan.musicEnabled && plan.music.isNotEmpty()) MusicGenerator(plan.music, sr, plan.seed) else null
            var pos = 0L
            while (pos < total) {
                val n = minOf(block.toLong(), total - pos).toInt()
                java.util.Arrays.fill(nb, 0f)
                narr?.read(pos, n, nb)
                narrMeter.process(nb, n)
                val hop = sr / envRate
                var k = 0
                while (k + hop <= n) {
                    var e = 0.0; for (j in k until k + hop) e += nb[j] * nb[j]
                    val db = 10 * log10(e / hop + 1e-12)
                    env[((pos + k) / hop).toInt()] = if (db > -42) 1f else 0f
                    k += hop
                }
                music?.render(pos, n, mb)?.also { musicMeter.process(mb, n) }
                pos += n
            }
            // smooth envelope: fast attack (60 ms look-ahead), slow release (600 ms)
            val sm = FloatArray(env.size)
            run {
                var g = 0f
                for (i in env.indices) {
                    val ahead = (i until minOf(env.size, i + 6)).any { env[it] > 0.5f }
                    val target = if (ahead) 1f else 0f
                    g = if (target > g) g + (target - g) * 0.5f else g + (target - g) * 0.035f
                    sm[i] = g
                }
            }
            val speechCoverage = env.count { it > 0.5f }.toDouble() / env.size
            val narrLufs = if (narr != null) narrMeter.integrated() else -70.0
            val musicLufs = musicMeter.integrated()
            val narrGain = if (narrLufs > -69) dbToGain(-16.0 - narrLufs) else 1.0
            val musicRef = if (narr != null) -16.0 else -16.0
            val gUnder = if (musicLufs > -69) dbToGain(musicRef + plan.musicUnderSpeechDb - musicLufs) else 0.0
            val gGaps = if (musicLufs > -69) dbToGain(musicRef + plan.musicInGapsDb - musicLufs) else 0.0

            val sfxClips = if (plan.sfxEnabled) plan.sfx.map { it to SfxSynth.make(it.kind, sr) } else emptyList()

            // ---- pass 1b: measure pre-limiter mix loudness (cheap re-run) to compute final gain
            progress("Measuring mix loudness")
            val mixMeter = LoudnessMeter(sr, 2)
            val buf = FloatArray(block * 2)
            val music2 = music?.let { MusicGenerator(plan.music, sr, plan.seed) }
            pos = 0
            while (pos < total) {
                val n = minOf(block.toLong(), total - pos).toInt()
                renderBlock(pos, n, narr, narrGain, music2, gUnder, gGaps, sm, envRate, sfxClips, nb, mb, buf, 1.0)
                mixMeter.process(buf, n); pos += n
            }
            val pre = mixMeter.integrated()
            val finalGain = if (pre > -69) dbToGain(plan.targetLufs - pre) else 1.0

            // ---- pass 2: render, limit, write
            progress("Writing final mix")
            val limiter = Limiter(sr, ceiling = dbToGain(-1.0).toFloat())
            val outMeter = LoudnessMeter(sr, 2)
            val music3 = music?.let { MusicGenerator(plan.music, sr, plan.seed) }
            var clipped = 0L
            WavWriter(out, sr, 2).use { w ->
                pos = 0
                while (pos < total) {
                    val n = minOf(block.toLong(), total - pos).toInt()
                    renderBlock(pos, n, narr, narrGain, music3, gUnder, gGaps, sm, envRate, sfxClips, nb, mb, buf, finalGain)
                    limiter.process(buf, n)
                    for (i in 0 until n * 2) if (abs(buf[i]) >= 0.9999f) clipped++
                    outMeter.process(buf, n)
                    w.write(buf, n * 2)
                    pos += n
                }
                // flush limiter look-ahead tail
                val tail = limiter.flush(); if (tail.isNotEmpty()) w.write(tail)
            }
            return MixReport(plan.durationSec, outMeter.integrated(), 20 * log10(outMeter.peak.toDouble().coerceAtLeast(1e-9)), narrLufs,
                plan.musicUnderSpeechDb, limiter.maxReductionDb, clipped, speechCoverage)
        } finally { narr?.close() }
    }

    private fun renderBlock(
        pos: Long, n: Int, narr: WavReader?, narrGain: Double, music: MusicGenerator?, gUnder: Double, gGaps: Double,
        env: FloatArray, envRate: Int, sfx: List<Pair<SfxCue, PcmClip>>, nb: FloatArray, mb: FloatArray, out: FloatArray, master: Double,
    ) {
        java.util.Arrays.fill(nb, 0f); narr?.read(pos, n, nb)
        if (music != null) music.render(pos, n, mb) else java.util.Arrays.fill(mb, 0f)
        for (f in 0 until n) {
            val ep = (pos + f).toDouble() / sr * envRate
            val i0 = ep.toInt().coerceIn(0, env.size - 1); val i1 = (i0 + 1).coerceAtMost(env.size - 1)
            val e = env[i0] + (env[i1] - env[i0]) * (ep - i0)
            val mg = gGaps + (gUnder - gGaps) * e
            val v = nb[f] * narrGain
            out[f * 2] = ((v + mb[f * 2] * mg) * master).toFloat()
            out[f * 2 + 1] = ((v + mb[f * 2 + 1] * mg) * master).toFloat()
        }
        for ((cue, clip) in sfx) {
            val start = (cue.timeSec * sr).toLong()
            if (start + clip.samples.size < pos || start >= pos + n) continue
            val g = dbToGain(cue.gainDb) * master
            for (f in 0 until n) {
                val idx = pos + f - start
                if (idx < 0 || idx >= clip.samples.size) continue
                val x = clip.samples[idx.toInt()] * g
                out[f * 2] += x.toFloat(); out[f * 2 + 1] += x.toFloat()
            }
        }
    }
}

/** Look-ahead peak limiter (5 ms) with smooth release. */
class Limiter(sr: Int, private val ceiling: Float) {
    private val look = sr / 200
    private val delay = FloatArray(look * 2)
    private var di = 0
    private var gain = 1f
    private val release = exp(-1.0 / (0.12 * sr)).toFloat()
    var maxReductionDb = 0.0; private set
    // monotonic deque for O(1) sliding-window maximum
    private val dqVal = FloatArray(look + 1); private val dqIdx = LongArray(look + 1)
    private var dqHead = 0; private var dqSize = 0; private var sampleNo = 0L

    fun process(buf: FloatArray, frames: Int) {
        for (f in 0 until frames) {
            val l = buf[f * 2]; val r = buf[f * 2 + 1]
            val pk = maxOf(abs(l), abs(r))
            val cap = dqVal.size
            while (dqSize > 0 && dqVal[(dqHead + dqSize - 1) % cap] <= pk) dqSize--
            dqVal[(dqHead + dqSize) % cap] = pk; dqIdx[(dqHead + dqSize) % cap] = sampleNo; dqSize++
            while (dqIdx[dqHead] <= sampleNo - look) { dqHead = (dqHead + 1) % cap; dqSize-- }
            sampleNo++
            val maxPk = dqVal[dqHead]
            val target = if (maxPk * gain > ceiling) ceiling / maxPk else minOf(1f, ceiling / maxOf(maxPk, 1e-6f))
            gain = if (target < gain) target else gain + (minOf(target, 1f) - gain) * (1 - release)
            maxReductionDb = maxOf(maxReductionDb, -20 * log10(gain.toDouble()))
            val ol = delay[di * 2]; val or = delay[di * 2 + 1]
            delay[di * 2] = l; delay[di * 2 + 1] = r
            di = (di + 1) % look
            buf[f * 2] = (ol * gain).coerceIn(-ceiling, ceiling); buf[f * 2 + 1] = (or * gain).coerceIn(-ceiling, ceiling)
        }
    }

    fun flush(): FloatArray {
        val out = FloatArray(look * 2)
        for (k in 0 until look) { out[k * 2] = (delay[di * 2] * gain).coerceIn(-ceiling, ceiling); out[k * 2 + 1] = (delay[di * 2 + 1] * gain).coerceIn(-ceiling, ceiling); di = (di + 1) % look }
        return out
    }
}

fun rmsDb(x: FloatArray): Double { var e = 0.0; for (v in x) e += v * v; return 20 * log10(sqrt(e / x.size.coerceAtLeast(1)) + 1e-12) }
