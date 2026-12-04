package studio.unwritten.core.narration

import kotlinx.serialization.Serializable
import studio.unwritten.core.model.Language

/** Local narration engines the app can drive. Voice IDs are "<prefix><voice>". */
@Serializable
enum class TtsEngineKind(val prefix: String) {
    /** Kokoro v1.0 through sherpa-onnx (on-device, offline). */
    KOKORO("kokoro:"),
    /** Android's built-in speech engine with offline voice data. */
    SYSTEM("system:");

    companion object {
        fun of(voiceId: String): TtsEngineKind? = entries.firstOrNull { voiceId.startsWith(it.prefix) }
    }
}

/**
 * Speaker table of the sherpa-onnx "kokoro-multi-lang-v1_0" model.
 *
 * Source of truth: k2-fsa/sherpa-onnx, scripts/kokoro/v1.0/generate_voices_bin.py at tag v2.0.3
 * (id2speaker, which defines the order speakers are written into voices.bin). CI re-reads that file
 * and fails if this list differs. The app never shows these names unless the installed voices.bin
 * contains exactly this many speakers.
 */
object KokoroV1Voices {
    const val MODEL_DIR = "kokoro-multi-lang-v1_0"

    /** Index = sherpa-onnx speaker id (sid). */
    val SPEAKERS: List<String> = listOf(
        "af_alloy", "af_aoede", "af_bella", "af_heart", "af_jessica", "af_kore",
        "af_nicole", "af_nova", "af_river", "af_sarah", "af_sky", "am_adam",
        "am_echo", "am_eric", "am_fenrir", "am_liam", "am_michael", "am_onyx",
        "am_puck", "am_santa", "bf_alice", "bf_emma", "bf_isabella", "bf_lily",
        "bm_daniel", "bm_fable", "bm_george", "bm_lewis", "ef_dora", "em_alex",
        "ff_siwis", "hf_alpha", "hf_beta", "hm_omega", "hm_psi", "if_sara",
        "im_nicola", "jf_alpha", "jf_gongitsune", "jf_nezumi", "jf_tebukuro", "jm_kumo",
        "pf_dora", "pm_alex", "pm_santa", "zf_xiaobei", "zf_xiaoni", "zf_xiaoxiao",
        "zf_xiaoyi", "zm_yunjian", "zm_yunxi", "zm_yunxia", "zm_yunyang", "em_santa",
    )

    /** voices.bin stores, per speaker, a float32 style tensor of shape (510, 1, 256). */
    const val BYTES_PER_SPEAKER: Long = 510L * 256L * 4L

    const val DEFAULT_ENGLISH = "am_michael"

    fun sid(name: String): Int? = SPEAKERS.indexOf(name).takeIf { it >= 0 }

    /** Number of speakers in an installed voices.bin, or null if its size is not a whole number of speakers. */
    fun speakerCount(voicesBinBytes: Long): Int? =
        if (voicesBinBytes > 0 && voicesBinBytes % BYTES_PER_SPEAKER == 0L) (voicesBinBytes / BYTES_PER_SPEAKER).toInt() else null

    /** Kokoro's naming convention: first letter = language/accent of the voice. */
    fun voiceLanguageCode(name: String): String = when (name.firstOrNull()) {
        'a' -> "en-US"; 'b' -> "en-GB"; 'e' -> "es"; 'f' -> "fr"; 'h' -> "hi"; 'i' -> "it"
        'j' -> "ja"; 'p' -> "pt-BR"; 'z' -> "zh"; else -> "?"
    }

    fun gender(name: String): String = when (name.getOrNull(1)) { 'f' -> "female"; 'm' -> "male"; else -> "" }

    /**
     * Production languages a Kokoro voice can narrate in this app. sherpa-onnx v2 phonemises Kokoro text
     * only through the lexicon files shipped with the model (lexicon-us-en.txt, lexicon-zh.txt), so Kokoro
     * narrates English only. Every one of the 54 speakers can read English text (non-English speakers with
     * their accent); Spanish and German text is not supported by Kokoro.
     */
    fun narrationLanguages(name: String, englishLexiconInstalled: Boolean): Set<Language> =
        if (englishLexiconInstalled && name in SPEAKERS) setOf(Language.EN) else emptySet()

    /** Native English speakers (American "a*", British "b*"); the others read English with their own accent. */
    fun isNativeEnglish(name: String) = name.startsWith("a") || name.startsWith("b")

    /** "am_michael" -> "Michael". */
    fun displayName(name: String) = name.substringAfter('_').replaceFirstChar { it.uppercase() }
}

/** One selectable voice as shown in Voice Settings. */
@Serializable
data class VoiceOption(
    val id: String,
    val name: String,
    val engine: TtsEngineKind,
    val voiceLanguage: String,
    val narrationLanguages: Set<Language>,
    val detail: String = "",
)

/** Voice and speed for one production language. */
@Serializable
data class LanguageVoice(val voiceId: String, val speed: Double = VoiceSettings.DEFAULT_SPEED) {
    val engine get() = TtsEngineKind.of(voiceId)
}

/** A channel's narration setup: independent voice and speed for every production language. */
@Serializable
data class ChannelVoice(val perLanguage: Map<Language, LanguageVoice> = defaults()) {
    fun forLanguage(l: Language): LanguageVoice = perLanguage[l] ?: defaults().getValue(l)
    fun with(l: Language, v: LanguageVoice) = copy(perLanguage = perLanguage + (l to v))

    companion object {
        fun defaults(): Map<Language, LanguageVoice> = mapOf(
            Language.EN to LanguageVoice(TtsEngineKind.KOKORO.prefix + KokoroV1Voices.DEFAULT_ENGLISH, VoiceSettings.DEFAULT_SPEED),
            Language.ES to LanguageVoice(TtsEngineKind.SYSTEM.prefix + VoiceSettings.SYSTEM_DEFAULT, 1.0),
            Language.DE to LanguageVoice(TtsEngineKind.SYSTEM.prefix + VoiceSettings.SYSTEM_DEFAULT, 1.0),
        )
        /** Engines that can narrate a language at all (Kokoro: English only). */
        fun enginesFor(l: Language): List<TtsEngineKind> = if (l == Language.EN) listOf(TtsEngineKind.KOKORO, TtsEngineKind.SYSTEM) else listOf(TtsEngineKind.SYSTEM)
    }
}

/** Persisted narration preferences of version 1 (one voice per language, one shared speed). Migrated to [ChannelVoice]. */
@Serializable
data class VoiceSettings(
    val language: Language = Language.EN,
    val voices: Map<Language, String> = mapOf(
        Language.EN to TtsEngineKind.KOKORO.prefix + KokoroV1Voices.DEFAULT_ENGLISH,
        Language.ES to TtsEngineKind.SYSTEM.prefix + SYSTEM_DEFAULT,
        Language.DE to TtsEngineKind.SYSTEM.prefix + SYSTEM_DEFAULT,
    ),
    val speed: Double = DEFAULT_SPEED,
) {
    fun voiceFor(lang: Language): String = voices[lang] ?: (TtsEngineKind.SYSTEM.prefix + SYSTEM_DEFAULT)
    fun withVoice(lang: Language, voiceId: String) = copy(voices = voices + (lang to voiceId))
    fun toChannelVoice() = ChannelVoice(Language.entries.associateWith { l -> LanguageVoice(voiceFor(l), speed) })

    companion object {
        const val DEFAULT_SPEED = 0.95
        const val MIN_SPEED = 0.5
        const val MAX_SPEED = 1.5
        /** The device's default offline voice for the language. */
        const val SYSTEM_DEFAULT = "default"
    }
}

/** Why a voice choice cannot be used (structured so the UI can localise it). */
enum class VoiceProblem { SPEED_OUT_OF_RANGE, UNKNOWN_ENGINE, VOICE_NOT_INSTALLED, LANGUAGE_NOT_SUPPORTED }

/**
 * Validates a voice choice against the voices actually available. Never substitutes another voice:
 * callers must surface the problem to the user.
 */
object VoiceValidator {
    fun problem(voiceId: String, language: Language, speed: Double, available: List<VoiceOption>): VoiceProblem? {
        if (speed.isNaN() || speed < VoiceSettings.MIN_SPEED || speed > VoiceSettings.MAX_SPEED) return VoiceProblem.SPEED_OUT_OF_RANGE
        TtsEngineKind.of(voiceId) ?: return VoiceProblem.UNKNOWN_ENGINE
        val v = available.firstOrNull { it.id == voiceId } ?: return VoiceProblem.VOICE_NOT_INSTALLED
        return if (language !in v.narrationLanguages) VoiceProblem.LANGUAGE_NOT_SUPPORTED else null
    }

    /** English explanation (logs, production errors); null when the voice can narrate [language]. */
    fun check(voiceId: String, language: Language, speed: Double, available: List<VoiceOption>): String? {
        val engine = TtsEngineKind.of(voiceId)
        val name = engine?.let { voiceId.removePrefix(it.prefix) } ?: voiceId
        val v = available.firstOrNull { it.id == voiceId }
        return when (problem(voiceId, language, speed, available)) {
            null -> null
            VoiceProblem.SPEED_OUT_OF_RANGE -> "Speech speed %.2f is outside the supported range %.2f–%.2f.".format(speed, VoiceSettings.MIN_SPEED, VoiceSettings.MAX_SPEED)
            VoiceProblem.UNKNOWN_ENGINE -> "Unknown voice \"$voiceId\"."
            VoiceProblem.VOICE_NOT_INSTALLED -> "Voice \"$name\" is not available in the installed ${engine!!.name.lowercase()} engine."
            VoiceProblem.LANGUAGE_NOT_SUPPORTED -> "Voice \"${v!!.name}\" (${v.voiceLanguage}) cannot narrate ${language.englishName}." +
                if (engine == TtsEngineKind.KOKORO) " The installed Kokoro model supports English narration only; choose the Android system voice for ${language.englishName}." else ""
        }
    }
}
