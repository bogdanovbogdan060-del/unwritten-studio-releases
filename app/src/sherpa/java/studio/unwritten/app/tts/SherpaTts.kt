package studio.unwritten.app.tts

// Compiled only with -Punwritten.sherpa=true after scripts/fetch_sherpa_onnx.sh has placed the official
// sherpa-onnx v2.0.3 Kotlin API (com.k2fsa.sherpa.onnx.Tts.kt) and arm64 native libraries under app/libs/sherpa-onnx/.

import android.content.Context
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsKokoroModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import studio.unwritten.core.audio.PcmClip
import studio.unwritten.core.model.ErrorCodes
import studio.unwritten.core.model.Language
import studio.unwritten.core.model.ProductionError
import studio.unwritten.core.model.ProductionException
import studio.unwritten.core.narration.KokoroV1Voices
import studio.unwritten.core.narration.TtsEngine
import studio.unwritten.core.narration.TtsEngineKind
import studio.unwritten.core.narration.TtsInfo
import studio.unwritten.core.narration.VoiceInfo
import studio.unwritten.core.narration.VoiceValidator
import java.io.File

/** Kokoro v1.0 (multi-speaker) through sherpa-onnx, fully offline. */
class KokoroTts(private val tts: OfflineTts, private val install: KokoroInstall) : TtsEngine {
    override val info = TtsInfo("sherpa-onnx-kokoro", KokoroV1Voices.MODEL_DIR, tts.sampleRate(), supportsSpeed = true)

    override fun voices() = install.options.filter { it.narrationLanguages.isNotEmpty() }
        .map { VoiceInfo(it.id, it.name, it.narrationLanguages.first(), "sherpa-onnx", KokoroV1Voices.sid(it.name)!!) }

    override fun check(voiceId: String, language: Language, speed: Double) = VoiceValidator.check(voiceId, language, speed, install.options)

    override suspend fun synthesize(text: String, voiceId: String, speed: Double, language: Language): PcmClip = withContext(Dispatchers.Default) {
        check(voiceId, language, speed)?.let { throw ProductionException(ProductionError(ErrorCodes.TTS_UNSUPPORTED_VOICE, null, it, false)) }
        val sid = KokoroV1Voices.sid(voiceId.removePrefix(TtsEngineKind.KOKORO.prefix))!!
        val audio = tts.generate(text = text, sid = sid, speed = speed.toFloat())
        if (audio.samples.isEmpty()) throw ProductionException(ProductionError(ErrorCodes.TTS_FAILED, null, "Kokoro produced no audio for: \"${text.take(60)}\"", true))
        PcmClip(audio.samples, audio.sampleRate)
    }

    fun release() = tts.release()
}

/** Piper/VITS voices (unchanged; not offered in Voice Settings until validated with sherpa-onnx v2). */
class SherpaTts(private val tts: OfflineTts, private val modelName: String, private val speakerIds: Map<String, Int>) : TtsEngine {
    override val info = TtsInfo("sherpa-onnx", modelName, tts.sampleRate(), supportsSpeed = true)
    override fun voices() = speakerIds.map { (name, id) -> VoiceInfo("piper:$name", name, Language.EN, "sherpa-onnx", id) }
    override suspend fun synthesize(text: String, voiceId: String, speed: Double, language: Language): PcmClip = withContext(Dispatchers.Default) {
        val sid = speakerIds[voiceId.substringAfter(':')] ?: throw ProductionException(ProductionError(ErrorCodes.TTS_UNSUPPORTED_VOICE, null, "Unknown Piper voice \"$voiceId\".", false))
        val audio = tts.generate(text = text, sid = sid, speed = speed.toFloat())
        PcmClip(audio.samples, audio.sampleRate)
    }
    fun release() = tts.release()
}

class SherpaTtsProvider : TtsProvider {
    override fun handles(voiceId: String) = voiceId.startsWith(TtsEngineKind.KOKORO.prefix) || voiceId.startsWith("piper:")

    override suspend fun create(context: Context, voiceId: String, modelsDir: File): TtsEngine = withContext(Dispatchers.IO) {
        if (voiceId.startsWith(TtsEngineKind.KOKORO.prefix)) {
            val install = KokoroInstalls.inspect(modelsDir, runtimeIncluded = true)
            install.problem?.let { p ->
                throw ProductionException(ProductionError(ErrorCodes.TTS_NOT_INSTALLED, null, when (p) {
                    KokoroProblem.MODEL_NOT_INSTALLED, KokoroProblem.RUNTIME_NOT_IN_BUILD -> "The Kokoro model is not installed. Install it in AI Models."
                    KokoroProblem.FILES_MISSING -> "The Kokoro installation is incomplete (missing ${install.missingFiles.joinToString()}). Reinstall it in AI Models."
                    KokoroProblem.SPEAKER_TABLE_MISMATCH -> "The installed Kokoro voices.bin holds ${install.speakerCount ?: "an invalid number of"} speakers, not the ${KokoroV1Voices.SPEAKERS.size} of Kokoro v1.0. Reinstall the model."
                    KokoroProblem.NO_ENGLISH_LEXICON -> "The installed Kokoro model has no English lexicon, so it cannot narrate. Reinstall the model."
                }, false))
            }
            val d = install.dir
            val cfg = OfflineTtsConfig(model = OfflineTtsModelConfig(
                kokoro = OfflineTtsKokoroModelConfig(model = "$d/model.onnx", voices = "$d/voices.bin", tokens = "$d/tokens.txt", lexicon = install.englishLexicon!!.absolutePath),
                numThreads = 4, debug = false, provider = "cpu"))
            val tts = OfflineTts(config = cfg)
            if (tts.numSpeakers() != KokoroV1Voices.SPEAKERS.size) {
                val n = tts.numSpeakers(); tts.release()
                throw ProductionException(ProductionError(ErrorCodes.TTS_NOT_INSTALLED, null, "The loaded Kokoro model reports $n speakers, not ${KokoroV1Voices.SPEAKERS.size}. Reinstall the model.", false))
            }
            KokoroTts(tts, install)
        } else {
            val name = voiceId.substringAfter(':')
            val dir = File(modelsDir, "vits-piper-$name")
            val onnx = dir.listFiles { f -> f.name.endsWith(".onnx") }!!.first()
            val cfg = OfflineTtsConfig(model = OfflineTtsModelConfig(vits = OfflineTtsVitsModelConfig(model = onnx.absolutePath, tokens = "$dir/tokens.txt", dataDir = "$dir/espeak-ng-data"), numThreads = 4, provider = "cpu"))
            SherpaTts(OfflineTts(config = cfg), "piper-$name", mapOf(name to 0))
        }
    }

    override fun release(engine: TtsEngine) { (engine as? KokoroTts)?.release(); (engine as? SherpaTts)?.release() }
}
