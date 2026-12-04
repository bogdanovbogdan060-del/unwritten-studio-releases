package studio.unwritten.core.model

import kotlinx.serialization.Serializable

/**
 * Video production languages. UI language (Bulgarian) is handled by the Android layer.
 * [baseWordsPerMinute] is a calibrated documentary-narration rate at speed 1.0; the actual rate is
 * re-measured from synthesized audio after narration (see [studio.unwritten.core.narration.NarrationTrack]).
 */
@Serializable
enum class Language(val code: String, val englishName: String, val nativeName: String, val baseWordsPerMinute: Double) {
    EN("en", "English", "English", 150.0),
    ES("es", "Spanish", "Español", 155.0),
    DE("de", "German", "Deutsch", 128.0);

    companion object {
        fun fromCode(code: String): Language = entries.firstOrNull { it.code.equals(code, true) } ?: EN
    }
}
