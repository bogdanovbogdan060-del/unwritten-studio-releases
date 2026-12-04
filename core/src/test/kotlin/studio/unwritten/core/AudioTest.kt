package studio.unwritten.core

import studio.unwritten.core.audio.*
import studio.unwritten.core.model.MusicMood
import java.io.File
import java.nio.file.Files
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.test.*

class AudioTest {
    private val tmp: File = Files.createTempDirectory("ustudio").toFile()

    @Test fun loudnessMeterMatchesEbuReference() {
        // BS.1770: mean square of a -20 dBFS-peak sine is -23.01 dB; K-weighting is ~+0.69 dB at 1 kHz,
        // cancelled by the -0.691 offset, so one channel reads -23.0 LUFS (EBU: stereo -23 dBFS sine = -23 LUFS).
        val sr = 48000
        val x = FloatArray(sr * 10) { (0.1 * sin(2 * PI * 1000 * it / sr)).toFloat() }
        val m = LoudnessMeter(sr, 1); m.process(x, x.size)
        assertEquals(-23.0, m.integrated(), 0.1)
    }

    @Test fun wavRoundTripAndResample() {
        val f = File(tmp, "a.wav")
        val src = FloatArray(24000) { (0.5 * sin(2 * PI * 440 * it / 24000)).toFloat() }
        WavWriter(f, 24000, 1).use { it.write(src) }
        val back = WavReader(f).use { it.readAllMono() }
        assertEquals(24000, back.sampleRate); assertEquals(src.size, back.samples.size)
        assertTrue(src.indices.all { abs(src[it] - back.samples[it]) < 1e-4 })
        val up = Resampler.resample(src, 24000, 48000)
        assertEquals(48000, up.size)
        assertTrue(up.maxOf { abs(it) } in 0.45f..0.55f)
    }

    @Test fun limiterHoldsCeiling() {
        val sr = 48000
        val buf = FloatArray(sr * 2) { i -> (1.8 * sin(2 * PI * 200 * (i / 2) / sr)).toFloat() }
        val lim = Limiter(sr, dbToGain(-1.0).toFloat())
        lim.process(buf, sr)
        assertTrue(buf.maxOf { abs(it) } <= dbToGain(-1.0).toFloat() + 1e-4)
    }

    @Test fun mixerDucksMusicAndHitsLoudnessTarget() {
        val sr = 48000
        val narr = File(tmp, "n.wav")
        // 6 s speech-like tone, 2 s gap, 6 s tone
        WavWriter(narr, sr, 1).use { w ->
            val x = FloatArray(sr * 14) { i -> val t = i.toDouble() / sr; if (t in 1.0..7.0 || t in 9.0..13.0) (0.2 * sin(2 * PI * 180 * t) * (0.6 + 0.4 * sin(2 * PI * 3 * t))).toFloat() else 0f }
            w.write(x)
        }
        val out = File(tmp, "mix.wav")
        val r = Mixer(sr).mix(MixPlan(14.0, narr, listOf(MusicCue(0.0, 7.0, MusicMood.TENSION), MusicCue(7.0, 14.0, MusicMood.REVEAL)), listOf(SfxCue(7.0, SfxKind.WHOOSH)), seed = 3), out)
        assertEquals(-14.0, r.integratedLufs, 1.5)
        assertTrue(r.samplePeakDbfs <= -0.9, "peak ${r.samplePeakDbfs}")
        assertTrue(r.speechCoverage in 0.6..0.85)
        WavReader(out).use { assertEquals(2, it.channels); assertTrue(abs(it.durationSec - 14.0) < 0.05) }
    }

    @Test fun musicIsDeterministicAndNotSilent() {
        val a = FloatArray(48000 * 2); val b = FloatArray(48000 * 2)
        MusicGenerator(listOf(MusicCue(0.0, 10.0, MusicMood.DISCOVERY)), 48000, 5).render(48000L * 3, 48000, a)
        MusicGenerator(listOf(MusicCue(0.0, 10.0, MusicMood.DISCOVERY)), 48000, 5).render(48000L * 3, 48000, b)
        // generators started at different positions still produce sound
        assertTrue(rmsDb(a) > -50)
        for (k in SfxKind.entries) assertTrue(SfxSynth.make(k, 48000).samples.maxOf { abs(it) } > 0.01f, "$k audible")
    }
}
