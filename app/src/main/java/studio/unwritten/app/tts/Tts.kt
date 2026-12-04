package studio.unwritten.app.tts

import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeout
import studio.unwritten.core.audio.PcmClip
import studio.unwritten.core.audio.WavReader
import studio.unwritten.core.model.ErrorCodes
import studio.unwritten.core.model.Language
import studio.unwritten.core.model.ProductionError
import studio.unwritten.core.model.ProductionException
import studio.unwritten.core.narration.TtsEngine
import studio.unwritten.core.narration.TtsEngineKind
import studio.unwritten.core.narration.VoiceOption
import studio.unwritten.core.narration.VoiceSettings
import studio.unwritten.core.narration.VoiceValidator
import studio.unwritten.core.narration.TtsInfo
import studio.unwritten.core.narration.VoiceInfo
import studio.unwritten.core.pipeline.ModelSlot
import java.io.File
import java.util.Locale

/**
 * Android system speech synthesis (Samsung TTS / Speech Services by Google), rendered to WAV offline when
 * the device has the language's voice data installed. Always available as a fallback engine.
 */
class SystemTts private constructor(private val tts: TextToSpeech, private val cache: File) : TtsEngine {
    companion object {
        suspend fun create(context: Context, cache: File): SystemTts {
            val ready = CompletableDeferred<Int>()
            val t = TextToSpeech(context.applicationContext) { status -> ready.complete(status) }
            val status = withTimeout(15_000) { ready.await() }
            if (status != TextToSpeech.SUCCESS) throw ProductionException(ProductionError(ErrorCodes.TTS_NOT_INSTALLED, null, "The device speech engine is not available.", false))
            return SystemTts(t, cache.apply { mkdirs() })
        }
        fun locale(l: Language): Locale = when (l) { Language.EN -> Locale.US; Language.ES -> Locale("es", "ES"); Language.DE -> Locale.GERMANY }
    }

    override val info = TtsInfo("android-tts", tts.defaultEngine ?: "system", 0, supportsSpeed = true)

    override fun voices(): List<VoiceInfo> = options().map { VoiceInfo(it.id, it.name, it.narrationLanguages.first(), "android-tts", note = it.detail) }

    /**
     * Offline-capable voices only. "system:default" is offered per language when the engine reports
     * offline data for it; named voices are offered when their data is installed.
     */
    fun options(): List<VoiceOption> {
        val out = ArrayList<VoiceOption>()
        val langs = Language.entries.filter { l -> runCatching { tts.isLanguageAvailable(locale(l)) >= TextToSpeech.LANG_AVAILABLE }.getOrDefault(false) }.toSet()
        if (langs.isNotEmpty()) out += VoiceOption(TtsEngineKind.SYSTEM.prefix + VoiceSettings.SYSTEM_DEFAULT, "Default device voice", TtsEngineKind.SYSTEM, "device", langs, info.model)
        runCatching { tts.voices.orEmpty() }.getOrDefault(emptySet())
            .filter { v -> !v.isNetworkConnectionRequired && v.features?.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED) != true }
            .mapNotNull { v -> Language.entries.firstOrNull { it.code == v.locale.language }?.let { l -> v to l } }
            .sortedBy { it.first.name }
            .forEach { (v, l) -> out += VoiceOption(TtsEngineKind.SYSTEM.prefix + v.name, v.name, TtsEngineKind.SYSTEM, v.locale.toLanguageTag(), setOf(l), v.locale.displayName) }
        return out
    }

    /** Installed speech engines (package label), e.g. "Speech Services by Google", "Samsung text-to-speech". */
    fun engines(): List<String> = runCatching { tts.engines.map { it.label ?: it.name } }.getOrDefault(emptyList())

    /** Whether offline narration in [l] is possible with the default engine, or why not. */
    fun languageStatus(l: Language): SystemLanguageStatus = when (runCatching { tts.isLanguageAvailable(locale(l)) }.getOrDefault(TextToSpeech.LANG_NOT_SUPPORTED)) {
        TextToSpeech.LANG_MISSING_DATA -> SystemLanguageStatus.MISSING_DATA
        TextToSpeech.LANG_NOT_SUPPORTED -> SystemLanguageStatus.NOT_SUPPORTED
        else -> SystemLanguageStatus.AVAILABLE
    }

    /** Voices for [l] the engine knows about but that need a download or a network connection (not offered). */
    fun unavailableVoiceCount(l: Language): Int = runCatching { tts.voices.orEmpty() }.getOrDefault(emptySet())
        .count { v -> v.locale.language == l.code && (v.isNetworkConnectionRequired || v.features?.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED) == true) }

    override fun check(voiceId: String, language: Language, speed: Double): String? = VoiceValidator.check(voiceId, language, speed, options())

    override suspend fun synthesize(text: String, voiceId: String, speed: Double, language: Language): PcmClip {
        // Use exactly the configured voice; never fall back to a different one.
        check(voiceId, language, speed)?.let { throw ProductionException(ProductionError(ErrorCodes.TTS_UNSUPPORTED_VOICE, null, it, false)) }
        val voiceName = voiceId.removePrefix(TtsEngineKind.SYSTEM.prefix)
        if (voiceName == VoiceSettings.SYSTEM_DEFAULT) tts.language = locale(language)
        else tts.voice = tts.voices.orEmpty().first { it.name == voiceName }
        tts.setSpeechRate(speed.toFloat())
        val out = File.createTempFile("sys", ".wav", cache)
        val id = out.name
        val done = CompletableDeferred<Boolean>()
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {}
            override fun onDone(utteranceId: String?) { if (utteranceId == id) done.complete(true) }
            @Deprecated("Deprecated in Java") override fun onError(utteranceId: String?) { if (utteranceId == id) done.complete(false) }
            override fun onError(utteranceId: String?, errorCode: Int) { if (utteranceId == id) done.complete(false) }
        })
        try {
            val r = tts.synthesizeToFile(text, Bundle(), out, id)
            val ok = r == TextToSpeech.SUCCESS && withTimeout(120_000) { done.await() }
            if (!ok || out.length() <= 44) throw ProductionException(ProductionError(ErrorCodes.TTS_FAILED, null, "The device speech engine failed to synthesise a sentence. Check that offline voice data for ${language.englishName} is installed.", true))
            return WavReader(out).use { it.readAllMono() }
        } finally { out.delete() }
    }

    fun shutdown() = tts.shutdown()
}

enum class SystemLanguageStatus { AVAILABLE, MISSING_DATA, NOT_SUPPORTED }

/** Engines that can be plugged in at build time (sherpa-onnx Kokoro/Piper when compiled with -Punwritten.sherpa=true). */
interface TtsProvider {
    fun handles(voiceId: String): Boolean
    suspend fun create(context: Context, voiceId: String, modelsDir: File): TtsEngine
    fun release(engine: TtsEngine)
}

object TtsProviders {
    val providers = mutableListOf<TtsProvider>()
}

class TtsSlot(private val context: Context, private val voiceId: () -> String, private val modelsDir: File, private val cache: File) : ModelSlot<TtsEngine> {
    override val name = "tts"
    private var engine: TtsEngine? = null
    private var provider: TtsProvider? = null
    override val loaded get() = engine != null
    override suspend fun acquire(): TtsEngine {
        engine?.let { return it }
        val v = voiceId()
        val p = TtsProviders.providers.firstOrNull { it.handles(v) }
        // Strict engine selection: a voice of one engine is never narrated by another.
        val e = when {
            p != null -> p.create(context, v, modelsDir).also { provider = p }
            v.startsWith(TtsEngineKind.SYSTEM.prefix) -> SystemTts.create(context, cache)
            v.startsWith(TtsEngineKind.KOKORO.prefix) -> throw ProductionException(ProductionError(ErrorCodes.TTS_NOT_INSTALLED, null,
                "The Kokoro engine is not included in this build of the app, so voice \"${v.removePrefix(TtsEngineKind.KOKORO.prefix)}\" cannot be used. Choose an Android system voice in Voice Settings.", false))
            else -> throw ProductionException(ProductionError(ErrorCodes.TTS_UNSUPPORTED_VOICE, null, "Unknown voice \"$v\".", false))
        }
        engine = e
        return e
    }
    override suspend fun release() {
        val e = engine ?: return
        if (e is SystemTts) e.shutdown() else provider?.release(e)
        engine = null; provider = null
    }
}
