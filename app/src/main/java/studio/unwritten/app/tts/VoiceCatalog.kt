package studio.unwritten.app.tts

import android.content.Context
import studio.unwritten.app.BuildConfig
import studio.unwritten.core.model.Language
import studio.unwritten.core.narration.KokoroV1Voices
import studio.unwritten.core.narration.TtsEngineKind
import studio.unwritten.core.narration.VoiceOption
import java.io.File

/** What is actually installed for Kokoro, determined from the files on disk (no model loading). */
data class KokoroInstall(
    val dir: File,
    val runtimeIncluded: Boolean,
    val missingFiles: List<String>,
    val speakerCount: Int?,
    val englishLexicon: File?,
    /** Non-null when Kokoro cannot be used; the reason is shown to the user. */
    val problem: KokoroProblem?,
    val options: List<VoiceOption>,
) {
    val usable get() = problem == null
}

enum class KokoroProblem { RUNTIME_NOT_IN_BUILD, MODEL_NOT_INSTALLED, FILES_MISSING, SPEAKER_TABLE_MISMATCH, NO_ENGLISH_LEXICON }

object KokoroInstalls {
    private val required = listOf("model.onnx", "voices.bin", "tokens.txt")
    private val englishLexicons = listOf("lexicon-us-en.txt", "lexicon-gb-en.txt")

    fun inspect(modelsDir: File, runtimeIncluded: Boolean = BuildConfig.SHERPA_ENABLED): KokoroInstall {
        val dir = File(modelsDir, KokoroV1Voices.MODEL_DIR)
        fun result(problem: KokoroProblem?, missing: List<String> = emptyList(), count: Int? = null, lex: File? = null, options: List<VoiceOption> = emptyList()) =
            KokoroInstall(dir, runtimeIncluded, missing, count, lex, problem, options)
        if (!dir.isDirectory) return result(if (runtimeIncluded) KokoroProblem.MODEL_NOT_INSTALLED else KokoroProblem.RUNTIME_NOT_IN_BUILD)
        val missing = required.filterNot { File(dir, it).isFile }
        if (missing.isNotEmpty()) return result(KokoroProblem.FILES_MISSING, missing)
        // Speakers come from the installed voices.bin; names are shown only if the count matches the verified table.
        val count = KokoroV1Voices.speakerCount(File(dir, "voices.bin").length())
        if (count != KokoroV1Voices.SPEAKERS.size) return result(KokoroProblem.SPEAKER_TABLE_MISMATCH, count = count)
        val lex = englishLexicons.map { File(dir, it) }.firstOrNull { it.isFile }
        val options = KokoroV1Voices.SPEAKERS.map { n ->
            VoiceOption(TtsEngineKind.KOKORO.prefix + n, n, TtsEngineKind.KOKORO, KokoroV1Voices.voiceLanguageCode(n),
                KokoroV1Voices.narrationLanguages(n, lex != null), KokoroV1Voices.gender(n))
        }
        val problem = when { !runtimeIncluded -> KokoroProblem.RUNTIME_NOT_IN_BUILD; lex == null -> KokoroProblem.NO_ENGLISH_LEXICON; else -> null }
        return result(problem, count = count, lex = lex, options = options)
    }
}

/** All voices the device can use right now, from every installed engine, plus what is missing and why. */
object VoiceCatalog {
    data class SystemStatus(
        val engines: List<String>,
        val defaultEngine: String?,
        val languages: Map<Language, SystemLanguageStatus>,
        val unavailableVoices: Map<Language, Int>,
    )

    data class Snapshot(val kokoro: KokoroInstall, val system: List<VoiceOption>, val systemError: String?, val systemStatus: SystemStatus? = null, val loadedAt: Long = System.currentTimeMillis()) {
        /** Only voices whose engine can actually run are offered for validation. */
        val usable: List<VoiceOption> get() = (if (kokoro.usable) kokoro.options else emptyList()) + system

        /** Voices of [engine] that can narrate [lang] (the only ones the voice list shows). */
        fun compatible(engine: TtsEngineKind, lang: Language): List<VoiceOption> = when (engine) {
            TtsEngineKind.KOKORO -> if (kokoro.usable) kokoro.options.filter { lang in it.narrationLanguages } else emptyList()
            TtsEngineKind.SYSTEM -> system.filter { lang in it.narrationLanguages }
        }
    }

    suspend fun load(context: Context, modelsDir: File): Snapshot {
        val kokoro = KokoroInstalls.inspect(modelsDir)
        var err: String? = null
        var status: SystemStatus? = null
        val system = try {
            val t = SystemTts.create(context, File(context.cacheDir, "tts"))
            try {
                status = SystemStatus(t.engines(), t.info.model, Language.entries.associateWith { t.languageStatus(it) }, Language.entries.associateWith { t.unavailableVoiceCount(it) })
                t.options()
            } finally { t.shutdown() }
        } catch (e: Exception) { err = e.message ?: e.toString(); emptyList() }
        return Snapshot(kokoro, system, err, status)
    }

    fun previewSentence(lang: Language) = when (lang) {
        Language.EN -> "This is the UNWRITTEN narration voice. In two thousand, Enron reported one hundred billion dollars in revenue."
        Language.ES -> "Esta es la voz de narración de UNWRITTEN. Una historia empresarial contada con datos verificados."
        Language.DE -> "Das ist die Erzählstimme von UNWRITTEN. Eine Wirtschaftsgeschichte, erzählt mit geprüften Fakten."
    }
}
