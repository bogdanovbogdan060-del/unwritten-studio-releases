package studio.unwritten.core.audio

import kotlinx.serialization.Serializable
import studio.unwritten.core.model.MusicMood
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin
import kotlin.random.Random

@Serializable
data class MusicCue(val startSec: Double, val endSec: Double, val mood: MusicMood, val intensity: Double = 0.6)

/**
 * Procedural documentary score. Every note is synthesized on the device, so the soundtrack is
 * original and free of licensing restrictions. Deterministic for a given seed (two-pass mixing).
 */
class MusicGenerator(private val cues: List<MusicCue>, private val sr: Int, private val seed: Long) {
    private class MoodSpec(val keyMidi: Int, val bpm: Double, val chords: List<IntArray>, val cutoff: Double, val pad: Double,
                           val bell: Double, val bellEvery: Int, val tick: Double, val pulse: Double, val arp: Double, val boom: Boolean)

    private fun spec(m: MusicMood) = when (m) {
        MusicMood.NEUTRAL -> MoodSpec(45, 78.0, listOf(intArrayOf(0, 3, 7), intArrayOf(-4, 0, 3), intArrayOf(3, 7, 10), intArrayOf(-2, 2, 5)), 1300.0, 0.55, 0.25, 4, 0.0, 0.0, 0.0, false)
        MusicMood.TENSION -> MoodSpec(38, 96.0, listOf(intArrayOf(0, 3, 7), intArrayOf(0, 3, 7), intArrayOf(1, 5, 8), intArrayOf(0, 3, 6)), 800.0, 0.5, 0.0, 0, 0.18, 0.45, 0.0, false)
        MusicMood.DISCOVERY -> MoodSpec(40, 100.0, listOf(intArrayOf(0, 3, 7), intArrayOf(-4, 0, 3), intArrayOf(-2, 2, 5), intArrayOf(0, 3, 7)), 1900.0, 0.45, 0.0, 0, 0.06, 0.0, 0.3, false)
        MusicMood.REVEAL -> MoodSpec(36, 84.0, listOf(intArrayOf(0, 3, 7), intArrayOf(-4, 0, 3), intArrayOf(5, 8, 12), intArrayOf(7, 11, 14)), 1500.0, 0.65, 0.2, 2, 0.0, 0.3, 0.0, true)
        MusicMood.SOMBER -> MoodSpec(41, 64.0, listOf(intArrayOf(0, 3, 7), intArrayOf(5, 8, 12), intArrayOf(-4, 0, 3), intArrayOf(-5, -1, 2)), 900.0, 0.5, 0.35, 2, 0.0, 0.0, 0.0, false)
        MusicMood.RESOLVE -> MoodSpec(48, 76.0, listOf(intArrayOf(0, 4, 7), intArrayOf(7, 11, 14), intArrayOf(9, 12, 16), intArrayOf(5, 9, 12)), 2200.0, 0.55, 0.3, 2, 0.0, 0.0, 0.0, false)
    }

    private fun mtof(m: Double) = 440.0 * 2.0.pow((m - 69) / 12)

    private class Voice(val freq: Double, val pan: Double, val attack: Double, val release: Double, val start: Long, var p1: Double, var p2: Double, var end: Long = Long.MAX_VALUE)
    private class Bell(val freq: Double, val start: Long, val decay: Double, val amp: Double, val pan: Double)

    private inner class Section(val cue: MusicCue, val idx: Int) {
        val s = spec(cue.mood)
        val rnd = Random(seed * 31 + idx)
        val startS = (cue.startSec * sr).toLong(); val endS = (cue.endSec * sr).toLong()
        val fade = (2.0 * sr).toLong()
        val beat = (60.0 / s.bpm * sr).toLong()
        val chordLen = beat * 8
        var chordIdx = -1
        val pads = ArrayList<Voice>()
        val bells = ArrayList<Bell>()
        val lpL = Biquad.lowPass(sr, s.cutoff * (0.7 + cue.intensity * 0.6), 0.8); val lpR = Biquad.lowPass(sr, s.cutoff * (0.7 + cue.intensity * 0.6), 0.8)
        val tickHp = Biquad.highPass(sr, 6000.0)
        var tickEnv = 0.0; var pulseEnv = 0.0; var pulseFreq = 0.0; var pulsePhase = 0.0; var subPhase = 0.0
        var boomEnv = if (s.boom) 1.0 else 0.0; var boomPhase = 0.0

        fun gainAt(n: Long): Double {
            val inF = ((n - (startS - fade / 2)).toDouble() / fade).coerceIn(0.0, 1.0)
            val outF = (((endS + fade / 2) - n).toDouble() / fade).coerceIn(0.0, 1.0)
            return inF * outF
        }

        fun render(n: Long, out: DoubleArray) {
            val local = n - startS + fade / 2
            if (local < 0) { out[0] = 0.0; out[1] = 0.0; return }
            val ci = ((local / chordLen) % s.chords.size).toInt()
            val chordNo = (local / chordLen).toInt()
            if (chordNo != chordIdx) {
                chordIdx = chordNo
                pads.forEach { if (it.end == Long.MAX_VALUE) it.end = n }
                val ch = s.chords[ci]
                ch.forEachIndexed { k, iv -> pads += Voice(mtof((s.keyMidi + 12 + iv).toDouble()), -0.5 + k * 0.5, 1.4, 1.8, n, rnd.nextDouble(), rnd.nextDouble()) }
                pads += Voice(mtof((s.keyMidi + 24 + ch[0]).toDouble()), 0.3, 2.0, 2.0, n, rnd.nextDouble(), rnd.nextDouble())
                pads.removeAll { it.end != Long.MAX_VALUE && n - it.end > (2.2 * sr) }
                pulseFreq = mtof((s.keyMidi - 12 + ch[0]).toDouble())
            }
            // beat events
            if (local % beat == 0L) {
                val b = (local / beat).toInt()
                if (s.bellEvery > 0 && b % s.bellEvery == 0 && rnd.nextDouble() < 0.8) {
                    val ch = s.chords[ci]; val note = s.keyMidi + 24 + ch[rnd.nextInt(ch.size)] + if (rnd.nextBoolean()) 12 else 0
                    bells += Bell(mtof(note.toDouble()), n, 2.6, s.bell, rnd.nextDouble() * 1.2 - 0.6)
                }
                if (s.pulse > 0 && b % 2 == 0) pulseEnv = 1.0
            }
            if (s.tick > 0 && local % (beat / 2) == 0L) tickEnv = if ((local / (beat / 2)) % 2 == 0L) 1.0 else 0.6
            if (s.arp > 0 && local % (beat / 2) == 0L) {
                val ch = s.chords[ci]; val step = ((local / (beat / 2)) % 6).toInt()
                val note = s.keyMidi + 24 + ch[step % ch.size] + if (step >= 3) 12 else 0
                bells += Bell(mtof(note.toDouble()), n, 0.55, s.arp, if (step % 2 == 0) -0.4 else 0.4)
            }
            var l = 0.0; var r = 0.0
            // pad (polyBLEP-free soft saw: 6 harmonics, cheap and alias-safe at these pitches)
            for (v in pads) {
                val t = (n - v.start).toDouble() / sr
                val env = (t / v.attack).coerceAtMost(1.0) * if (v.end != Long.MAX_VALUE) (1 - (n - v.end).toDouble() / sr / v.release).coerceAtLeast(0.0) else 1.0
                if (env <= 0) continue
                v.p1 += v.freq * 1.0035 / sr; v.p2 += v.freq * 0.9965 / sr
                if (v.p1 > 1) v.p1 -= 1.0; if (v.p2 > 1) v.p2 -= 1.0
                var x = Tables.saw(v.p1) + Tables.saw(v.p2)
                x *= env * 0.07 * s.pad
                l += x * (1 - v.pan) * 0.7; r += x * (1 + v.pan) * 0.7
            }
            l = lpL.process(l); r = lpR.process(r)
            // sub drone
            subPhase += mtof(s.keyMidi.toDouble() - 12) / sr
            val sub = Tables.sin(subPhase) * 0.12 * (0.6 + cue.intensity * 0.4)
            l += sub; r += sub
            // bells / arp
            val it = bells.iterator()
            while (it.hasNext()) {
                val b = it.next(); val t = (n - b.start).toDouble() / sr
                if (t > b.decay * 3) { it.remove(); continue }
                val env = minOf(1.0, t / 0.004) * exp(-t / b.decay * 2.2)
                val ph = b.freq * t
                val x = (Tables.sin(ph) + 0.35 * Tables.sin(2 * ph) * exp(-t * 3) + 0.15 * Tables.sin(3.01 * ph) * exp(-t * 5)) * env * 0.16 * b.amp
                l += x * (1 - b.pan); r += x * (1 + b.pan)
            }
            // tension pulse & ticks
            if (s.pulse > 0) {
                pulseEnv *= exp(-1.0 / (0.16 * sr)); pulsePhase += pulseFreq / sr
                val p = Tables.sin(pulsePhase) * pulseEnv * 0.3 * s.pulse; l += p; r += p
            }
            if (s.tick > 0) {
                tickEnv *= exp(-1.0 / (0.012 * sr))
                val x = tickHp.process((rnd.nextDouble() * 2 - 1) * tickEnv) * s.tick; l += x * 0.8; r += x
            }
            if (boomEnv > 0.0005) {
                boomEnv *= exp(-1.0 / (0.9 * sr)); val t = local.toDouble() / sr
                boomPhase += (40.0 + 50 * exp(-t * 6)) / sr
                val x = Tables.sin(boomPhase) * boomEnv * 0.5; l += x; r += x
            }
            val g = gainAt(n) * (0.75 + 0.5 * cue.intensity)
            out[0] = l * g; out[1] = r * g
        }
    }

    private val sections = cues.mapIndexed { i, c -> Section(c, i) }
    private val reverb = Reverb(sr)
    private val tmp = DoubleArray(2)

    /** Renders stereo interleaved frames for absolute sample positions [startFrame, startFrame+frames). */
    fun render(startFrame: Long, frames: Int, out: FloatArray) {
        for (f in 0 until frames) {
            val n = startFrame + f
            var l = 0.0; var r = 0.0
            for (s in sections) {
                if (n < s.startS - s.fade / 2 || n > s.endS + s.fade / 2) continue
                s.render(n, tmp); l += tmp[0]; r += tmp[1]
            }
            reverb.process(l, r, tmp)
            out[f * 2] = (l * 0.8 + tmp[0] * 0.35).toFloat(); out[f * 2 + 1] = (r * 0.8 + tmp[1] * 0.35).toFloat()
        }
    }
}

/** Compact Freeverb-style stereo reverb. */
class Reverb(sr: Int) {
    private val scale = sr / 44100.0
    private class Comb(size: Int, val fb: Double, val damp: Double) {
        val buf = DoubleArray(size); var i = 0; var store = 0.0
        fun p(x: Double): Double { val y = buf[i]; store = y * (1 - damp) + store * damp; buf[i] = x + store * fb; i = (i + 1) % buf.size; return y }
    }
    private class AllPass(size: Int) {
        val buf = DoubleArray(size); var i = 0
        fun p(x: Double): Double { val b = buf[i]; val y = -x + b; buf[i] = x + b * 0.5; i = (i + 1) % buf.size; return y }
    }
    private val combsL = intArrayOf(1116, 1188, 1277, 1356).map { Comb((it * scale).toInt(), 0.84, 0.25) }
    private val combsR = intArrayOf(1139, 1211, 1300, 1379).map { Comb((it * scale).toInt(), 0.84, 0.25) }
    private val apL = intArrayOf(556, 441).map { AllPass((it * scale).toInt()) }
    private val apR = intArrayOf(579, 464).map { AllPass((it * scale).toInt()) }
    fun process(l: Double, r: Double, out: DoubleArray) {
        val x = (l + r) * 0.08
        var yl = 0.0; var yr = 0.0
        for (c in combsL) yl += c.p(x); for (c in combsR) yr += c.p(x)
        for (a in apL) yl = a.p(yl); for (a in apR) yr = a.p(yr)
        out[0] = yl; out[1] = yr
    }
}

/** Lookup tables: phase in cycles (any real value). */
object Tables {
    private const val N = 4096
    private val sinT = DoubleArray(N + 1) { kotlin.math.sin(2 * PI * it / N) }
    /** Band-limited saw (6 harmonics) — alias-free for the pad register. */
    private val sawT = DoubleArray(N + 1) { i -> var x = 0.0; for (h in 1..6) x += kotlin.math.sin(2 * PI * h * i / N) / h; x * 0.55 }
    private fun lookup(t: DoubleArray, phase: Double): Double {
        val p = (phase - kotlin.math.floor(phase)) * N
        val i = p.toInt(); val f = p - i
        return t[i] + (t[i + 1] - t[i]) * f
    }
    fun sin(phase: Double): Double = lookup(sinT, phase)
    fun saw(phase: Double): Double = lookup(sawT, phase)
}
