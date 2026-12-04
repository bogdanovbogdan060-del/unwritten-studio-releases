package studio.unwritten.core.narration

import kotlinx.serialization.Serializable
import studio.unwritten.core.audio.*
import studio.unwritten.core.model.*
import studio.unwritten.core.util.Text
import studio.unwritten.core.util.sha256Hex
import java.io.File

@Serializable
data class VoiceInfo(val id: String, val displayName: String, val language: Language, val engine: String, val speakerId: Int = 0, val note: String = "")

data class TtsInfo(val engine: String, val model: String, val sampleRate: Int, val supportsSpeed: Boolean, val supportsEmotion: Boolean = false, val isTestDouble: Boolean = false)

/** Local speech synthesis engine (sherpa-onnx Kokoro/Piper, Android system TTS, espeak-ng in the harness). */
interface TtsEngine {
    val info: TtsInfo
    fun voices(): List<VoiceInfo>
    suspend fun synthesize(text: String, voiceId: String, speed: Double, language: Language): PcmClip
    /** Returns why [voiceId] cannot narrate [language] at [speed], or null if it can. Engines must not substitute voices. */
    fun check(voiceId: String, language: Language, speed: Double): String? = null
}

@Serializable
data class SentenceTiming(val text: String, val startSec: Double, val endSec: Double)

@Serializable
data class SegmentTiming(val segmentId: String, val chapterIndex: Int, val startSec: Double, val endSec: Double, val sentences: List<SentenceTiming>)

@Serializable
data class NarrationTrack(
    val wavPath: String,
    val sampleRate: Int,
    val totalSec: Double,
    val segments: List<SegmentTiming>,
    val voiceId: String,
    val engine: String,
    val measuredWordsPerMinute: Double,
    val loudnessLufs: Double,
) {
    fun segment(id: String) = segments.firstOrNull { it.segmentId == id }
}

/** Language-aware normalisation so local TTS reads figures, currencies and acronyms naturally. */
class TextNormalizer(private val lang: Language, private val dictionary: Map<String, String> = emptyMap()) {
    private val scales = mapOf(
        Language.EN to mapOf("bn" to "billion", "b" to "billion", "m" to "million", "k" to "thousand", "tn" to "trillion"),
        Language.ES to mapOf("bn" to "mil millones", "b" to "mil millones", "m" to "millones", "k" to "mil"),
        Language.DE to mapOf("bn" to "Milliarden", "b" to "Milliarden", "m" to "Millionen", "k" to "Tausend"),
    )
    private val currency = mapOf(
        Language.EN to mapOf('$' to "dollars", '€' to "euros", '£' to "pounds"),
        Language.ES to mapOf('$' to "dólares", '€' to "euros", '£' to "libras"),
        Language.DE to mapOf('$' to "Dollar", '€' to "Euro", '£' to "Pfund"),
    )
    private val percent = mapOf(Language.EN to "percent", Language.ES to "por ciento", Language.DE to "Prozent")
    private val defaultAcronyms = mapOf("SEC" to "S.E.C.", "CEO" to "C.E.O.", "CFO" to "C.F.O.", "FBI" to "F.B.I.", "IPO" to "I.P.O.", "LLC" to "L.L.C.", "FTC" to "F.T.C.", "DOJ" to "D.O.J.", "U.S." to "U.S.")

    fun normalize(input: String): String {
        var s = input
        for ((k, v) in dictionary) s = s.replace(Regex("\\b${Regex.escape(k)}\\b"), v)
        // $4.2bn / $4.2 billion / €3m  -> "4.2 billion dollars"
        s = Regex("""([$€£])\s?(\d[\d,.]*)\s?(trillion|billion|million|thousand|bn|tn|b|m|k)?\b""", RegexOption.IGNORE_CASE).replace(s) { m ->
            val cur = currency[lang]!![m.groupValues[1][0]] ?: ""
            val num = localizeDecimal(m.groupValues[2])
            val sc = m.groupValues[3].lowercase().let { scales[lang]!![it] ?: localizeScale(it) }
            listOf(num, sc, cur).filter { it.isNotBlank() }.joinToString(" ")
        }
        s = Regex("""(\d[\d,.]*)\s?%""").replace(s) { m -> "${localizeDecimal(m.groupValues[1])} ${percent[lang]}" }
        for ((k, v) in defaultAcronyms) if (lang == Language.EN) s = s.replace(Regex("(?<![\\w.])${Regex.escape(k)}(?![\\w])"), v)
        s = s.replace("—", ", ").replace("–", ", ").replace("…", "...").replace(Regex("\\s+"), " ")
        return s.trim()
    }

    private fun localizeScale(w: String) = when (lang) {
        Language.EN -> w
        Language.ES -> when (w) { "trillion" -> "billones"; "billion" -> "mil millones"; "million" -> "millones"; "thousand" -> "mil"; else -> w }
        Language.DE -> when (w) { "trillion" -> "Billionen"; "billion" -> "Milliarden"; "million" -> "Millionen"; "thousand" -> "Tausend"; else -> w }
    }

    private fun localizeDecimal(n: String): String {
        val clean = n.trimEnd('.', ',')
        if (lang == Language.EN) return clean.replace(",", "")
        // "4.2" written in English-style sources should be spoken as "4,2" in es/de
        return if (Regex("""^\d+\.\d{1,2}$""").matches(clean)) clean.replace('.', ',') else clean
    }
}

data class NarrationConfig(
    val sampleRate: Int = 48000,
    val sentencePause: Double = 0.30,
    val questionPause: Double = 0.40,
    val paragraphPause: Double = 0.65,
    val chapterPause: Double = 1.20,
    val hookPause: Double = 0.95,
)

/**
 * Builds the complete narration track sentence by sentence. Each sentence is cached on disk by
 * content hash, so an interrupted narration resumes without re-synthesising finished sentences.
 */
class NarrationBuilder(private val tts: TtsEngine, private val cacheDir: File, private val cfg: NarrationConfig = NarrationConfig()) {

    suspend fun build(script: Script, settings: ProductionSettings, dictionary: Map<String, String>, out: File, progress: (String) -> Unit): NarrationTrack {
        cacheDir.mkdirs()
        // Refuse unsupported voice/language/speed combinations before any audio is produced.
        tts.check(settings.voiceId, settings.language, settings.voiceSpeed)?.let { reason ->
            throw ProductionException(ProductionError(ErrorCodes.TTS_UNSUPPORTED_VOICE, Stage.NARRATION, reason, false, "voice=${settings.voiceId} lang=${settings.language} speed=${settings.voiceSpeed}"))
        }
        val normalizer = TextNormalizer(script.language, dictionary)
        val units = buildList {
            add(Triple("hook", 0, script.selectedHook.text))
            script.chapters.forEach { ch -> ch.segments.forEach { add(Triple(it.id, ch.index, it.narration)) } }
        }
        val totalSentences = units.sumOf { Text.sentences(it.third).size }
        var done = 0
        val timings = mutableListOf<SegmentTiming>()
        val meter = LoudnessMeter(cfg.sampleRate, 1)
        var t = 0.0
        var words = 0
        WavWriter(out, cfg.sampleRate, 1).use { w ->
            fun silence(sec: Double) { val n = (sec * cfg.sampleRate).toInt(); if (n > 0) { w.write(FloatArray(n)); t += n.toDouble() / cfg.sampleRate } }
            silence(0.5)
            units.forEachIndexed { ui, (segId, chIdx, text) ->
                val segStart = t
                val sentTimings = mutableListOf<SentenceTiming>()
                val sentences = Text.sentences(text)
                sentences.forEachIndexed { si, sentence ->
                    done++
                    progress("Narrating sentence $done/$totalSentences")
                    val spoken = normalizer.normalize(sentence)
                    val clip = synthCached(spoken, settings)
                    val trimmed = trimSilence(clip)
                    val pcm = if (trimmed.sampleRate == cfg.sampleRate) trimmed.samples else Resampler.resample(trimmed.samples, trimmed.sampleRate, cfg.sampleRate)
                    fade(pcm, cfg.sampleRate)
                    val s0 = t
                    w.write(pcm); meter.process(pcm, pcm.size)
                    t += pcm.size.toDouble() / cfg.sampleRate
                    sentTimings += SentenceTiming(sentence, s0, t)
                    words += sentence.wordCount()
                    if (si < sentences.lastIndex) silence(if (sentence.trimEnd('"', '”').endsWith("?")) cfg.questionPause else cfg.sentencePause)
                }
                timings += SegmentTiming(segId, chIdx, segStart, t, sentTimings)
                val next = units.getOrNull(ui + 1)
                silence(when {
                    next == null -> 1.5
                    segId == "hook" -> cfg.hookPause
                    next.second != chIdx -> cfg.chapterPause
                    else -> cfg.paragraphPause
                })
            }
        }
        val speechSec = timings.sumOf { s -> s.sentences.sumOf { it.endSec - it.startSec } }
        return NarrationTrack(out.absolutePath, cfg.sampleRate, t, timings, settings.voiceId, tts.info.engine + "/" + tts.info.model,
            if (speechSec > 0) words / (speechSec / 60) else 0.0, meter.integrated())
    }

    private suspend fun synthCached(text: String, settings: ProductionSettings): PcmClip {
        val key = sha256Hex("${tts.info.engine}|${tts.info.model}|${settings.voiceId}|${settings.voiceSpeed}|$text").take(32)
        val f = File(cacheDir, "$key.wav")
        if (f.exists() && f.length() > 44) runCatching { WavReader(f).use { return it.readAllMono() } }
        val clip = tts.synthesize(text, settings.voiceId, settings.voiceSpeed, settings.language)
        if (clip.samples.isEmpty()) throw ProductionException(ProductionError(ErrorCodes.TTS_FAILED, Stage.NARRATION, "The voice engine returned no audio for: \"${text.take(80)}\"", true))
        val tmp = File(cacheDir, "$key.tmp")
        WavWriter(tmp, clip.sampleRate, 1).use { it.write(clip.samples) }
        tmp.renameTo(f)
        return clip
    }

    /** Removes leading/trailing silence (< -48 dBFS) so pauses are controlled precisely by the builder. */
    fun trimSilence(c: PcmClip): PcmClip {
        val win = c.sampleRate / 100
        val thr = 0.004f
        fun loud(i: Int): Boolean { var m = 0f; for (k in i until minOf(c.samples.size, i + win)) m = maxOf(m, kotlin.math.abs(c.samples[k])); return m > thr }
        var a = 0; while (a < c.samples.size && !loud(a)) a += win
        var b = c.samples.size - win; while (b > a && !loud(b)) b -= win
        val pad = c.sampleRate / 50
        val s = (a - pad).coerceAtLeast(0); val e = (b + win + pad).coerceAtMost(c.samples.size)
        return if (e <= s) c else PcmClip(c.samples.copyOfRange(s, e), c.sampleRate)
    }

    private fun fade(x: FloatArray, sr: Int) {
        val n = minOf(sr / 200, x.size / 2)
        for (i in 0 until n) { val g = i.toFloat() / n; x[i] *= g; x[x.size - 1 - i] *= g }
    }
}
